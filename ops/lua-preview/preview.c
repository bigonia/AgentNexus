#include <stdio.h>
#include <stdlib.h>
#include <stdint.h>
#include <string.h>
#include "lvgl.h"
#include "src/misc/lv_text_private.h"
#include "sdui_lua_ui.h"
static uint16_t pixels[128*128], buffer[128*128];
static void flush(lv_display_t *display,const lv_area_t *area,uint8_t *map) {
    uint16_t *src=(uint16_t *)map;
    for(int y=area->y1;y<=area->y2;y++) for(int x=area->x1;x<=area->x2;x++) pixels[y*128+x]=*src++;
    lv_display_flush_ready(display);
}
static char *read_file(const char *path,size_t *length) {
    FILE *f=fopen(path,"rb");if(!f)return NULL;
    fseek(f,0,SEEK_END);long n=ftell(f);rewind(f);
    if(n<0 || n>262144){fclose(f);return NULL;}
    char *s=malloc(n+1);*length=fread(s,1,n,f);s[*length]=0;fclose(f);return s;
}
static void inspect(lv_obj_t *obj,cJSON *labels) {
    if(lv_obj_check_type(obj,&lv_label_class)) {
        cJSON *item=cJSON_CreateObject(); lv_point_t size;
        lv_text_get_size(&size,lv_label_get_text(obj),lv_obj_get_style_text_font(obj,0),
            lv_obj_get_style_text_letter_space(obj,0),lv_obj_get_style_text_line_space(obj,0),lv_obj_get_width(obj),LV_TEXT_FLAG_NONE);
        cJSON_AddStringToObject(item,"text",lv_label_get_text(obj));
        cJSON_AddNumberToObject(item,"x",lv_obj_get_x(obj));
        cJSON_AddNumberToObject(item,"y",lv_obj_get_y(obj));
        cJSON *missing=cJSON_CreateArray(); const char *text=lv_label_get_text(obj);uint32_t index=0;
        while(text[index]) {
            uint32_t code=lv_text_encoded_next(text,&index);lv_font_glyph_dsc_t glyph;
            if(code>=32 && (!lv_font_get_glyph_dsc(lv_obj_get_style_text_font(obj,0),&glyph,code,0) || glyph.is_placeholder))
                cJSON_AddItemToArray(missing,cJSON_CreateNumber(code));
        }
        cJSON_AddItemToObject(item,"missingGlyphs",missing);
        cJSON_AddNumberToObject(item,"width",lv_obj_get_width(obj));
        cJSON_AddNumberToObject(item,"height",lv_obj_get_height(obj));
        cJSON_AddNumberToObject(item,"textHeight",size.y);
        cJSON_AddBoolToObject(item,"overflow",size.y>lv_obj_get_height(obj));
        cJSON_AddItemToArray(labels,item);
    }
    for(unsigned i=0;i<lv_obj_get_child_count(obj);i++) inspect(lv_obj_get_child(obj,i),labels);
}
int main(int argc,char **argv) {
    if(argc<4){fprintf(stderr,"usage: lua-preview source.lua body.json output.ppm [tickMs]\n");return 2;}
    size_t length,json_length;char *source=read_file(argv[1],&length),*json=read_file(argv[2],&json_length);
    if(!source||!json)return 2;
    cJSON *body=cJSON_Parse(json);if(!body)return 2;
    lv_init();lv_display_t *display=lv_display_create(128,128);
    lv_display_set_color_format(display,LV_COLOR_FORMAT_RGB565);
    lv_display_set_buffers(display,buffer,NULL,sizeof(buffer),LV_DISPLAY_RENDER_MODE_PARTIAL);
    lv_display_set_flush_cb(display,flush);
    lv_font_t font=lv_font_montserrat_14; font.fallback=&lv_font_source_han_sans_sc_14_cjk;
    sdui_lua_ui_init(&font,&font,&font);
    sdui_lua_ui_load_source(source,length);
    const char *error=sdui_lua_ui_check(body);
    if(error){fprintf(stderr,"contract error: %s\n",error);return 3;}
    if(sdui_lua_ui_render(body)!=ESP_OK){fprintf(stderr,"render error: %s\n",sdui_lua_ui_error());return 3;}
    unsigned tick=argc>4?(unsigned)strtoul(argv[4],NULL,10):0;
    for(unsigned t=0;t<tick;t+=10){lv_tick_inc(10);lv_timer_handler();}
    lv_refr_now(display);
    FILE *out=fopen(argv[3],"wb");if(!out)return 2;fprintf(out,"P6\n128 128\n255\n");
    for(unsigned i=0;i<128*128;i++){unsigned r=(pixels[i]>>11)&31,g=(pixels[i]>>5)&63,b=pixels[i]&31;fputc((r<<3)|(r>>2),out);fputc((g<<2)|(g>>4),out);fputc((b<<3)|(b>>2),out);}fclose(out);
    cJSON *report=cJSON_CreateObject(),*labels=cJSON_CreateArray();inspect(lv_screen_active(),labels);
    cJSON_AddBoolToObject(report,"ok",1);cJSON_AddStringToObject(report,"renderer","firmware Lua bridge / LVGL 9.4.0");
    cJSON_AddStringToObject(report,"fontProfile","LCD_085: Montserrat14 + built-in SourceHanSansSC14 fallback");
    cJSON_AddItemToObject(report,"labels",labels);char *result=cJSON_PrintUnformatted(report);puts(result);
    free(result);cJSON_Delete(report);cJSON_Delete(body);free(source);free(json);return 0;
}
