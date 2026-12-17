#include <assert.h>
#include "../main/controller_state.h"
int main(void){
    button_state b;button_init(&b,true,0);
    assert(!button_poll(&b,true,100));
    assert(!button_poll(&b,false,101));assert(!button_poll(&b,false,121));
    assert(!button_poll(&b,true,122));assert(!button_poll(&b,false,125));
    assert(!button_poll(&b,true,128));assert(!button_poll(&b,true,147));
    assert(button_poll(&b,true,148));assert(!button_poll(&b,true,500));
    event_state e={0};event_press(&e,1,100);
    assert(e.seq==1&&event_live(&e,349));assert(!event_ack(&e,2));
    assert(!event_live(&e,350));event_press(&e,2,360);assert(event_ack(&e,2));
    assert(!event_live(&e,361));event_press(&e,3,370);
    event_press(&e,1,380);assert(e.button==1&&e.seq==4);
    phone_state p={0};assert(phone_duty(&p,0)==0);
    assert(phone_observe(&p,REELER_STATUS|REELER_AWAKE,1,100));assert(phone_duty(&p,100)==1023);
    assert(!phone_observe(&p,REELER_STATUS|REELER_AWAKE,1,200));assert(phone_duty(&p,4100)==0);
    assert(phone_observe(&p,REELER_STATUS,2,5000));assert(phone_duty(&p,6000)<phone_duty(&p,7500));
    assert(phone_observe(&p,REELER_STATUS|REELER_MAINTENANCE,3,8000));
    assert(phone_duty(&p,8000)==1023&&phone_duty(&p,8500)==0);
    return 0;
}
