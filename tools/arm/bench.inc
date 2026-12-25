#include <random>
#include <cstdio>
#include <cstdlib>
int main(int c,char**v){int W=c>4?atoi(v[4]):128,H=W*3/4;const char*what=v[1];int N=6;std::vector<std::vector<uint16_t>> fr(N,std::vector<uint16_t>((size_t)W*H));
 std::minstd_rand g(1);std::vector<float> no(65536);std::normal_distribution<float> nd;for(auto&x:no)x=nd(g);
 for(int n=0;n<N;n++)for(int y=0;y<H;y++)for(int x=0;x<W;x++){float X=x+2*n,Y=y-4*n;float s=.02f+.4f*(.5f+.5f*sinf(X*.07f)*sinf(Y*.05f+X*.01f))+(((int)X/40+(int)Y/40)%5==0?.3f:0);s+=no[g()&65535]*sqrtf(8e-4f*s);fr[n][(size_t)y*W+x]=(uint16_t)clamp(64+s*959,0,1023);}
 std::vector<Frame> f;for(auto&a:fr)f.push_back({(const uint8_t*)a.data(),W*2});
 Floats sum((size_t)W*H),we((size_t)W*H/4),map(17*13*4);for(int i=0;i<17*13;i++)for(int p=0;p<4;p++)map[i*4+p]=2.2f+.04f*((i%17-8)*(i%17-8))+.01f*p;std::vector<int32_t> out((size_t)W*H);
 // b: a bracket of one frame at a quarter of the light and two full ones, with the bright patches blown out
 bool br=what[0]=='b';if(br){f.resize(3);for(int n=0;n<3;n++){for(auto&p:fr[n])p=(uint16_t)clamp(64+(p-64)*(n?2.4f:.6f),0,1023);f[n].ratio=n?4:1;f[n].noiseS=8e-4f;f[n].noiseO=1e-6f;}}
 bool m1=br||what[0]=='m'||what[0]=='a',d1=what[0]=='d'||what[0]=='a';
 if(m1){Merge m;m.width=W;m.height=H;for(int i=0;i<4;i++)m.black[i]=64;m.white=1023;m.noiseS=8e-4f;m.noiseO=0;m.sum=sum.data();m.weight=we.data();m.bracketed=br;for(float&l:m.whiteLight)l=1.5f;
  m.run(f,-1);}
 else{for(size_t i=0;i<sum.size();i++)sum[i]=(fr[0][i]-64)/959.f;for(auto&x:we)x=6;}
 if(d1){Develop d;d.w=W;d.h=H;d.image=sum.data();d.weights=we.data();d.frames=5;int cf[4]={1,0,2,1},pl[4]={1,0,3,2};float wb[4]={2.1f,1,1.f,1.6f},mx[9]={1.65f,-.65f,0,-.25f,1.24f,.01f,.07f,-1.05f,1.98f};memcpy(d.cfa,cf,16);memcpy(d.plane,pl,16);memcpy(d.wb,wb,16);memcpy(d.matrix,mx,36);d.noiseS=8e-4f;d.noiseO=0;d.mapColumns=17;d.mapRows=13;d.map=map.data();d.gain=2;d.localTone=.5f;d.denoise=c>3?atof(v[3]):.6f;d.contrast=.3f;d.automatic=1;d.asked=0;
  d.out=out.data();d.run();}
 FILE*o=fopen(v[2],"wb");fwrite(d1?(void*)out.data():(void*)sum.data(),4,sum.size(),o);fclose(o);}
