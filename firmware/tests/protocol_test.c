#include <assert.h>
#include "../main/controller_state.h"
int main(void){
    reeler_packet p={.kind=0x12,.id={1,2,3,4,5,6},.boot=0x12345678,.seq=0xabcd},q;
    uint8_t ad[REELER_ADV_SIZE];reeler_advertisement(ad,&p);
    const uint8_t vector[]={0x1e,0x21,0x01,0x21,0x9a,0x5c,0x7e,0x3b,0x43,0xa2,0x6e,0x4d,0x13,0x7e,0x80,0x4b,0x1a,0x9f,0x12,1,2,3,4,5,6,0x78,0x56,0x34,0x12,0xcd,0xab};
    assert(!memcmp(ad,vector,sizeof(ad)));
    assert(reeler_parse_ad(ad,sizeof(ad),&q));
    assert(q.kind==p.kind&&q.boot==p.boot&&q.seq==p.seq&&!memcmp(q.id,p.id,6));
    assert(!reeler_parse_ad(ad,sizeof(ad)-1,&q));
    ad[18]=0x30;assert(!reeler_parse_ad(ad,sizeof(ad),&q));
    return 0;
}
