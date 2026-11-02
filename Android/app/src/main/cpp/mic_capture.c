#include <dlfcn.h>
#include <errno.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include "pixel10_mmap/tinyalsa_abi.h"

static volatile sig_atomic_t stopped;
static void stop_capture(int ignored) { (void)ignored; stopped = 1; }
static void put16(FILE *f, uint16_t v) { fputc(v & 255, f); fputc(v >> 8, f); }
static void put32(FILE *f, uint32_t v) { put16(f, v & 65535); put16(f, v >> 16); }
static void header(FILE *f, uint32_t bytes) {
    rewind(f); fwrite("RIFF",1,4,f);put32(f,bytes+36);fwrite("WAVEfmt ",1,8,f);
    put32(f,16);put16(f,1);put16(f,1);put32(f,48000);put32(f,96000);
    put16(f,2);put16(f,16);fwrite("data",1,4,f);put32(f,bytes);
}
int main(int argc, char **argv) {
    if (argc != 9) { fprintf(stderr,"capture WAV STOP READY CARD DEVICE CHANNELS SELECTED OWNER_PID\n");return 2; }
    int card=atoi(argv[4]), device=atoi(argv[5]), channels=atoi(argv[6]), selected=atoi(argv[7]);
    int owner=atoi(argv[8]);
    if(card<0||card>8||device<0||device>128||channels<1||channels>8||selected<0||selected>=channels||owner<2)return 2;
    void *lib=NULL;
    const char *names[]={"/vendor/lib64/libtinyalsa.so","/system/lib64/libtinyalsa.so","libtinyalsa.so",NULL};
    for(int i=0;names[i]&&!lib;i++)lib=dlopen(names[i],RTLD_NOW);
    if(!lib){fprintf(stderr,"tinyalsa: %s\n",dlerror());return 3;}
    struct pcm *(*open_pcm)(unsigned,unsigned,unsigned,struct pcm_config*)=dlsym(lib,"pcm_open");
    int (*ready_pcm)(const struct pcm*)=dlsym(lib,"pcm_is_ready");
    const char *(*error_pcm)(const struct pcm*)=dlsym(lib,"pcm_get_error");
    int (*read_pcm)(struct pcm*,void*,unsigned)=dlsym(lib,"pcm_read");
    int (*close_pcm)(struct pcm*)=dlsym(lib,"pcm_close");
    if(!open_pcm||!ready_pcm||!error_pcm||!read_pcm||!close_pcm)return 4;
    struct pcm_config cfg={0};cfg.channels=channels;cfg.rate=48000;cfg.period_size=1024;cfg.period_count=4;cfg.format=0;
    struct pcm *pcm=open_pcm(card,device,0x10000000u,&cfg);
    if(!pcm||!ready_pcm(pcm)){fprintf(stderr,"pcm_open: %s\n",pcm?error_pcm(pcm):"null");if(pcm)close_pcm(pcm);return 5;}
    FILE *out=fopen(argv[1],"r+b");if(!out){perror("WAV");close_pcm(pcm);return 6;}
    header(out,0);fflush(out);
    struct sigaction action={0};action.sa_handler=stop_capture;sigemptyset(&action.sa_mask);
    sigaction(SIGTERM,&action,NULL);sigaction(SIGINT,&action,NULL);
    FILE *proof=fopen(argv[3],"w");
    if(!proof){perror("READY");fclose(out);close_pcm(pcm);return 7;}
    fprintf(proof,"%d\n",getpid());fclose(proof);
    int16_t *input=calloc(1024*channels,sizeof(int16_t)),output[1024];
    if(!input){fclose(out);close_pcm(pcm);return 8;}
    uint32_t bytes=0;int failed=0;
    while(!stopped && kill(owner,0)==0 && access(argv[2],F_OK)!=0 && bytes < 96000u*7200u) {
        int status=read_pcm(pcm,input,1024*channels*sizeof(int16_t));
        if(status!=0){if(!stopped){fprintf(stderr,"pcm_read: %s\n",error_pcm(pcm));failed=1;}break;}
        for(int i=0;i<1024;i++)output[i]=input[i*channels+selected];
        if(fwrite(output,sizeof(int16_t),1024,out)!=1024){perror("write");failed=1;break;}
        bytes+=sizeof(output);
    }
    header(out,bytes);fflush(out);fsync(fileno(out));fclose(out);close_pcm(pcm);free(input);
    fprintf(stdout,"CAPTURE_COMPLETE frames=%u channels=%d selected=%d\n",bytes/2,channels,selected);
    return failed?9:0;
}
