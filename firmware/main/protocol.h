#pragma once
#include <stdbool.h>
#include <stdint.h>
#include <stddef.h>
#include <string.h>

/* Legacy nonconnectable advertisement: one 128-bit service-data AD,
 * no Flags or name. UUID is 9f1a4b80-7e13-4d6e-a243-3b7e5c9a2101.
 * Payload is exactly 13 bytes, so the full advertisement is 31 bytes. */
#define REELER_PACKET_SIZE 13
#define REELER_ADV_SIZE 31
#define REELER_HEARTBEAT 0x10
#define REELER_BUTTON_FIRST 0x11
#define REELER_BUTTON_LAST 0x13
#define REELER_BUILD_INFO 0x14
#define REELER_UPTIME 0x15
#define REELER_STATUS 0x20
#define REELER_AWAKE 0x01
#define REELER_MAINTENANCE 0x02
#define REELER_READY 0x04
#define REELER_ACK 0x08
#define REELER_EVENT_MS 250
#define REELER_PHONE_TIMEOUT_MS 4000
static const uint8_t reeler_uuid_le[16] = {
    0x01,0x21,0x9a,0x5c,0x7e,0x3b,0x43,0xa2,0x6e,0x4d,0x13,0x7e,0x80,0x4b,0x1a,0x9f
};
typedef struct {
    uint8_t kind;
    uint8_t id[6];
    uint32_t boot;
    uint16_t seq;
} reeler_packet;
static inline void reeler_encode(uint8_t out[REELER_PACKET_SIZE], const reeler_packet *p) {
    out[0]=p->kind; memcpy(out+1,p->id,6);
    for(unsigned i=0;i<4;i++)out[7+i]=(uint8_t)(p->boot>>(8*i));
    out[11]=(uint8_t)p->seq;out[12]=(uint8_t)(p->seq>>8);
}
static inline bool reeler_decode(const uint8_t *data,size_t len,reeler_packet *p) {
    if(len!=REELER_PACKET_SIZE)return false;
    uint8_t kind=data[0];
    if(!((kind>=REELER_HEARTBEAT&&kind<=REELER_UPTIME)||(kind&0xf0)==REELER_STATUS))return false;
    p->kind=kind;memcpy(p->id,data+1,6);
    p->boot=0;for(unsigned i=0;i<4;i++)p->boot|=(uint32_t)data[7+i]<<(8*i);
    p->seq=(uint16_t)(data[11]|(uint16_t)data[12]<<8);
    return p->boot!=0;
}
static inline void reeler_advertisement(uint8_t out[REELER_ADV_SIZE], const reeler_packet *p) {
    out[0]=30;out[1]=0x21;memcpy(out+2,reeler_uuid_le,16);reeler_encode(out+18,p);
}
static inline bool reeler_parse_ad(const uint8_t *data,size_t len,reeler_packet *p) {
    size_t i=0;
    while(i<len){
        size_t n=data[i++];
        if(!n)break;
        if(n>len-i)return false;
        if(n==30&&data[i]==0x21&&!memcmp(data+i+1,reeler_uuid_le,16))
            return reeler_decode(data+i+17,REELER_PACKET_SIZE,p);
        i+=n;
    }
    return false;
}
