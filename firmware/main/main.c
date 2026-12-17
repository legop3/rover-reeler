// Dedicated connectionless Rover Reeler controller, original dual-core ESP32.
#include <stdatomic.h>
#include <stdint.h>
#include <string.h>
#include "driver/gpio.h"
#include "driver/ledc.h"
#include "esp_log.h"
#include "esp_mac.h"
#include "esp_random.h"
#include "esp_timer.h"
#include "nvs_flash.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "freertos/queue.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "host/ble_hs.h"
#include "host/ble_gap.h"
#include "controller_state.h"
#include "keepalive.h"

static const char *TAG="reeler";
static const gpio_num_t buttons[3]={GPIO_NUM_25,GPIO_NUM_26,GPIO_NUM_27};
#define MCU_LED GPIO_NUM_23
#define PHONE_LED GPIO_NUM_22
static atomic_bool radio_ready=false;
static uint8_t own_addr_type;
static uint8_t device_id[6];
static atomic_uint_least32_t boot_id;
static QueueHandle_t status_queue;
static QueueHandle_t ack_queue;
static uint32_t ms(void){return (uint32_t)(esp_timer_get_time()/1000);}

static int gap_event(struct ble_gap_event *event,void *arg){
    (void)arg;
    if(event->type==BLE_GAP_EVENT_DISC){
        reeler_packet p;
        if(reeler_parse_ad(event->disc.data,event->disc.length_data,&p)&&
            (p.kind&0xf0)==REELER_STATUS&&!memcmp(p.id,device_id,6)&&p.boot==atomic_load(&boot_id)){
            xQueueOverwrite(status_queue,&p);
            if(p.kind&REELER_ACK)xQueueOverwrite(ack_queue,&p);
        }
    }
    return 0;
}
static void on_reset(int reason){
    ESP_LOGW(TAG,"NimBLE reset: %d",reason);
    atomic_store(&radio_ready,false);
}
static void on_sync(void){
    int rc=ble_hs_id_infer_auto(0,&own_addr_type);
    if(rc){ESP_LOGE(TAG,"BLE identity unavailable: %d",rc);return;}
    if(!atomic_load(&boot_id)){
        uint32_t nonce=esp_random();atomic_store(&boot_id,nonce?nonce:1);
    }
    atomic_store(&radio_ready,true);
    ESP_LOGI(TAG,"BLE radio ready");
}
static void host_task(void *arg){
    (void)arg;nimble_port_run();nimble_port_freertos_deinit();
}
static bool start_scan(void){
    if(ble_gap_disc_active())return true;
    struct ble_gap_disc_params p={0};
    p.passive=1;p.filter_duplicates=0;p.itvl=64;p.window=32;
    int rc=ble_gap_disc(own_addr_type,BLE_HS_FOREVER,&p,gap_event,NULL);
    if(rc){ESP_LOGW(TAG,"Scan start failed: %d",rc);return false;}
    return true;
}
static bool advertise(const reeler_packet *p){
    uint8_t data[REELER_ADV_SIZE];reeler_advertisement(data,p);
    // Run from controller task, not a GAP callback. Stop before replacing
    // legacy payload, without stopping the simultaneous passive scanner.
    if(ble_gap_adv_active()&&ble_gap_adv_stop()!=0)return false;
    int rc=ble_gap_adv_set_data(data,sizeof(data));
    if(rc){ESP_LOGW(TAG,"Advertising data failed: %d",rc);return false;}
    struct ble_gap_adv_params params={0};
    params.conn_mode=BLE_GAP_CONN_MODE_NON;params.disc_mode=BLE_GAP_DISC_MODE_NON;
    params.itvl_min=160;params.itvl_max=160; // 100 ms legacy nonconnectable
    rc=ble_gap_adv_start(own_addr_type,NULL,BLE_HS_FOREVER,&params,gap_event,NULL);
    if(rc){ESP_LOGW(TAG,"Advertising start failed: %d",rc);return false;}
    return true;
}
static void led_init(void){
    ledc_timer_config_t timer={.speed_mode=LEDC_LOW_SPEED_MODE,.duty_resolution=LEDC_TIMER_10_BIT,
        .timer_num=LEDC_TIMER_0,.freq_hz=1000,.clk_cfg=LEDC_AUTO_CLK};
    ESP_ERROR_CHECK(ledc_timer_config(&timer));
    ledc_channel_config_t c={.gpio_num=MCU_LED,.speed_mode=LEDC_LOW_SPEED_MODE,.channel=LEDC_CHANNEL_0,
        .timer_sel=LEDC_TIMER_0,.duty=0,.hpoint=0};
    ESP_ERROR_CHECK(ledc_channel_config(&c));
    c.gpio_num=PHONE_LED;c.channel=LEDC_CHANNEL_1;ESP_ERROR_CHECK(ledc_channel_config(&c));
}
static void led(ledc_channel_t ch,uint16_t duty){
    ledc_set_duty(LEDC_LOW_SPEED_MODE,ch,duty);ledc_update_duty(LEDC_LOW_SPEED_MODE,ch);
}
static void controller_task(void *arg){
    (void)arg;
    button_state keys[3]={0};event_state event={0};phone_state phone={0};
    reeler_packet previous={0};bool have_adv=false,was_ready=false;
    uint32_t ready_at=0,next_scan=0,next_adv=0,flash_until=0,radio_since=0;
    bool inputs_ready=false;
    for(;;){
        uint32_t now=ms();
        bool synced=atomic_load(&radio_ready);
        if(!synced){
            have_adv=false;was_ready=false;inputs_ready=false;phone.seen=false;event.active=false;
            led(LEDC_CHANNEL_0,now%400<200?1023:0);led(LEDC_CHANNEL_1,0);
            vTaskDelay(pdMS_TO_TICKS(10));continue;
        }
        if(!was_ready){
            // A held contact during boot or radio reset cannot create an edge.
            for(unsigned i=0;i<3;i++)button_init(&keys[i],gpio_get_level(buttons[i])==0,now);
            was_ready=true;ready_at=now;radio_since=now;next_scan=now;next_adv=now;
        }
        if((int32_t)(now-next_scan)>=0){
            start_scan();next_scan=now+1000;
        }
        reeler_packet p;
        if(xQueueReceive(status_queue,&p,0)==pdPASS&&p.boot==atomic_load(&boot_id))
            phone_observe(&phone,p.kind,p.seq,now);
        if(xQueueReceive(ack_queue,&p,0)==pdPASS&&p.boot==atomic_load(&boot_id))
            event_ack(&event,p.seq);
        // Exactly one current burst, never a queue. A newer deliberate edge
        // supersedes an older unacknowledged one; no action after a long outage.
        for(unsigned i=0;inputs_ready&&i<3;i++){
            if(button_poll(&keys[i],gpio_get_level(buttons[i])==0,now)){
                event_press(&event,(uint8_t)(i+1),now);flash_until=now+80;next_adv=now;
            }
        }
        reeler_packet out={.kind=REELER_HEARTBEAT,.boot=atomic_load(&boot_id),.seq=event.seq};
        memcpy(out.id,device_id,6);
        if(event_live(&event,now))out.kind=(uint8_t)(REELER_HEARTBEAT+event.button);
        else {
            // Multiplex diagnostics only during idle, not at the expense of input.
            uint32_t phase=(now-ready_at)%5000;
            if(phase>=3500&&phase<4000){out.kind=REELER_BUILD_INFO;out.seq=REELER_BUILD;}
            else if(phase>=4000&&phase<4500){out.kind=REELER_UPTIME;out.seq=(uint16_t)(esp_timer_get_time()/60000000LL);}
        }
        bool changed=!have_adv||out.kind!=previous.kind||out.seq!=previous.seq||out.boot!=previous.boot;
        if((changed||!ble_gap_adv_active())&&(int32_t)(now-next_adv)>=0){
            have_adv=advertise(&out);
            if(have_adv){
                previous=out;next_adv=now;
                if(!inputs_ready){
                    for(unsigned i=0;i<3;i++)button_init(&keys[i],gpio_get_level(buttons[i])==0,now);
                    inputs_ready=true;
                }
            }
            else next_adv=now+50;
        }
        // LED 1 means radio usable; double flash if it remains unavailable.
        bool usable=have_adv;
        uint16_t duty=usable?((int32_t)(flash_until-now)>0?180:1023):
            ((now-radio_since>2000)?((now%1000<100||(now%1000>=200&&now%1000<300))?1023:0):(now%400<200?1023:0));
        led(LEDC_CHANNEL_0,duty);
        led(LEDC_CHANNEL_1,phone_duty(&phone,now));
        vTaskDelay(pdMS_TO_TICKS(10));
    }
}
void app_main(void){
    led_init();
    gpio_config_t input={.pin_bit_mask=(1ULL<<25)|(1ULL<<26)|(1ULL<<27),.mode=GPIO_MODE_INPUT,
        .pull_up_en=GPIO_PULLUP_ENABLE,.pull_down_en=GPIO_PULLDOWN_DISABLE,.intr_type=GPIO_INTR_DISABLE};
    ESP_ERROR_CHECK(gpio_config(&input));
    ESP_ERROR_CHECK(esp_read_mac(device_id,ESP_MAC_BT));
    status_queue=xQueueCreate(1,sizeof(reeler_packet));ack_queue=xQueueCreate(1,sizeof(reeler_packet));
    configASSERT(status_queue&&ack_queue);
    configASSERT(xTaskCreate(controller_task,"reeler_input",4096,NULL,5,NULL)==pdPASS);
    // No bonds, GATT service, Wi-Fi, or Classic Bluetooth stack.
    ESP_ERROR_CHECK(nvs_flash_init());
    ESP_ERROR_CHECK(nimble_port_init());
    ble_hs_cfg.reset_cb=on_reset;ble_hs_cfg.sync_cb=on_sync;
    nimble_port_freertos_init(host_task);
    keepalive_start();
}
