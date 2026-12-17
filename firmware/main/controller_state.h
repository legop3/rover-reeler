#pragma once
#include "protocol.h"

#define DEBOUNCE_MS 20
typedef struct { bool raw,stable,armed; uint32_t changed; } button_state;
static inline void button_init(button_state *b,bool down,uint32_t now){
    *b=(button_state){.raw=down,.stable=down,.armed=!down,.changed=now};
}
static inline bool button_poll(button_state *b,bool down,uint32_t now){
    if(down!=b->raw){b->raw=down;b->changed=now;}
    if(b->raw==b->stable||now-b->changed<DEBOUNCE_MS)return false;
    b->stable=b->raw;
    if(!b->stable){b->armed=true;return false;}
    bool press=b->armed;b->armed=false;return press;
}
typedef struct {
    bool active;
    uint8_t button;
    uint16_t seq;
    uint32_t until;
} event_state;
static inline void event_press(event_state *e,uint8_t button,uint32_t now){
    e->seq++;e->button=button;e->active=true;e->until=now+REELER_EVENT_MS;
}
static inline bool event_live(event_state *e,uint32_t now){
    if(e->active&&(int32_t)(now-e->until)>=0)e->active=false;
    return e->active;
}
static inline bool event_ack(event_state *e,uint16_t seq){
    if(!e->active||e->seq!=seq)return false;
    e->active=false;return true;
}
typedef struct { bool seen; uint8_t kind; uint16_t seq; uint32_t seen_at; } phone_state;
static inline bool phone_observe(phone_state *p,uint8_t kind,uint16_t seq,uint32_t now){
    if(p->seen&&p->kind==kind&&p->seq==seq)return false;
    *p=(phone_state){.seen=true,.kind=kind,.seq=seq,.seen_at=now};return true;
}
static inline bool phone_online(const phone_state *p,uint32_t now){
    return p->seen&&now-p->seen_at<REELER_PHONE_TIMEOUT_MS;
}
/* PWM duty 0..1023. A triangle squared gives a gentle breathing curve. */
static inline uint16_t phone_duty(const phone_state *p,uint32_t now){
    if(!phone_online(p,now))return 0;
    if(p->kind&REELER_MAINTENANCE)return now%1000<500?1023:0;
    if(p->kind&REELER_AWAKE)return 1023;
    uint32_t phase=now%3000;
    uint32_t x=phase<1500?phase:3000-phase;
    return (uint16_t)(12+1011*x*x/2250000);
}
