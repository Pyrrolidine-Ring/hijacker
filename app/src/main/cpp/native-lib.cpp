#include <jni.h>
#include <string>
#include <stdlib.h>
#include <android/log.h>
#include <cstring>
#include <cstdio>
#include <cctype>

/*
    Copyright (C) 2016  Christos Kyriakopoylos

    This program is free software: you can redistribute it and/or modify
    it under the terms of the GNU General Public License as published by
    the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    This program is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU General Public License for more details.

    You should have received a copy of the GNU General Public License
    along with this program.  If not, see <http://www.gnu.org/licenses/>
 */

void logd(char* str){
    __android_log_write(ANDROID_LOG_INFO, "CPP", str);
}

static void copy_jutf8_line(JNIEnv* env, jstring str, char* buffer, size_t buf_max){
    const char *nativeString = env->GetStringUTFChars(str, 0);
    if(nativeString == nullptr){
        buffer[0] = '\0';
        return;
    }
    size_t n = strnlen(nativeString, buf_max - 1);
    memcpy(buffer, nativeString, n);
    buffer[n] = '\0';
    env->ReleaseStringUTFChars(str, nativeString);
}

/** ESSID column through manufacturer suffix {@code  - Vendor}; cap length. */
static void copy_essid_field(char* dest, const char* src, size_t dest_max){
    size_t k = 0;
    while(k + 1 < dest_max && src[k] && src[k] != '\n' && src[k] != '\r'){
        if(src[k]==' ' && src[k+1]=='-' && src[k+2]==' '){
            break;
        }
        dest[k] = src[k];
        k++;
    }
    dest[k] = '\0';
}

/** airodump-ng screen line: {@code XX:XX:...} at {@code mac} (17 chars, no leading space). */
static int valid_mac_field(const char* mac){
    for(int k = 0; k < 17; k++){
        unsigned char c = (unsigned char)mac[k];
        if(k % 3 == 2){
            if(c != ':') return 0;
        }else if(!isxdigit(c)){
            return 0;
        }
    }
    return 1;
}

static void skip_spaces_c(char **pp){
    while(**pp == ' ' || **pp == '\t') (*pp)++;
}

/** Word for ENC/CIPHER/AUTH (no spaces inside airodump-ng tokens). */
static void next_token_c(char **pp, char *dest, size_t dmax){
    skip_spaces_c(pp);
    size_t i = 0;
    while(**pp && **pp != ' ' && i + 1 < dmax){
        dest[i++] = *(*pp)++;
    }
    dest[i] = '\0';
}

/**
 * First 17 chars of an AP row: {@code XX:XX:XX:XX:XX:XX}. {@code script(1)} / dumb tty lines may omit
 * the leading space airodump-ng uses in a real terminal, so we detect the MAC after optional spaces.
 */
static char* modern_ap_mac_field(char* buf){
    char* p = buf;
    skip_spaces_c(&p);
    if(valid_mac_field(p)){
        return p;
    }
    if(p[0] == ' ' && valid_mac_field(p + 1)){
        return p + 1;
    }
    return nullptr;
}

/**
 * Parses current airodump-ng AP rows (built with snprintf, not the legacy fixed grid).
 * {@code mac_start} points at the first byte of the 17-char BSSID field.
 * {@code has_rxq}: single-channel / single-freq adds an RXQ column after PWR.
 * Returns 1 if this line was consumed as an AP row.
 */
static int parse_modern_ap_line(JNIEnv* env, jclass jclass1, jmethodID method_ap, char* mac_start, int has_rxq){
    if(mac_start == nullptr || (int)strlen(mac_start) < 24) return 0;
    if(!valid_mac_field(mac_start)) return 0;

    char *numstart = mac_start + 17;
    while(*numstart == ' ') numstart++;

    int pwr = 0, dataps = 0, ch = 0, mb = 0, rxq = 0;
    unsigned long beacons = 0, data = 0;
    int nch = 0;
    int got;
    if(has_rxq){
        got = sscanf(numstart, "%d %d %lu %lu %d %d %d%n",
            &pwr, &rxq, &beacons, &data, &dataps, &ch, &mb, &nch);
        if(got < 7) return 0;
    }else{
        got = sscanf(numstart, "%d %lu %lu %d %d %d%n",
            &pwr, &beacons, &data, &dataps, &ch, &mb, &nch);
        if(got < 6) return 0;
    }

    char *p = numstart + nch;
    /* Non-802.11ax lines append two single-char QoS/preamble markers before ENC. */
    if(p[0] == 'e' || p[0] == '.'){
        p += 2;
    }else if(p[0] == ' ' && (p[1] == 'e' || p[1] == '.')){
        p += 2;
    }
    skip_spaces_c(&p);

    char bssid[18];
    memcpy(bssid, mac_start, 17);
    bssid[17] = '\0';

    char enc[16] = {0};
    char cipher[24] = {0};
    char auth[24] = {0};
    char essid[192] = {0};

    if(strncmp(p, "WPA3", 4) == 0){ memcpy(enc, "WPA3", 5); p += 4; }
    else if(strncmp(p, "WPA2", 4) == 0){ memcpy(enc, "WPA2", 5); p += 4; }
    else if(strncmp(p, "WPA ", 4) == 0){ memcpy(enc, "WPA", 4); p += 4; }
    else if(strncmp(p, "WEP ", 4) == 0){ memcpy(enc, "WEP", 4); p += 4; }
    else if(strncmp(p, "OPN ", 4) == 0){ memcpy(enc, "OPN", 4); p += 4; }
    else if(strncmp(p, "WPA", 3) == 0 && p[3] == ' '){ memcpy(enc, "WPA", 4); p += 4; }

    skip_spaces_c(&p);
    next_token_c(&p, cipher, sizeof(cipher));
    next_token_c(&p, auth, sizeof(auth));
    skip_spaces_c(&p);

    if(*p == '<'){
        strcpy(essid, "<hidden>");
    }else{
        copy_essid_field(essid, p, sizeof(essid));
    }

    jstring s1 = env->NewStringUTF(essid);
    jstring s2 = env->NewStringUTF(bssid);
    jstring s3 = env->NewStringUTF(enc);
    jstring s4 = env->NewStringUTF(cipher);
    jstring s5 = env->NewStringUTF(auth);
    env->CallStaticVoidMethod(jclass1, method_ap, s1, s2, s3, s4, s5,
        pwr, (int)beacons, (int)data, 0, ch);
    return 1;
}

extern "C" jint Java_com_hijacker_Airodump_main(JNIEnv* env, jobject obj, jstring str, jint off){
    int i, j;
    const size_t BUF_MAX = 2048;
    char *buffer = (char*)malloc(BUF_MAX);
    if(buffer == nullptr) return 0;
    copy_jutf8_line(env, str, buffer, BUF_MAX);

    i=(int)strlen(buffer)-1;
    while(i>=0 && buffer[i]==' ') i--;
    buffer[i+1]='\0';

    jclass jclass1 = env->FindClass("com/hijacker/Airodump");
    jmethodID method_ap = env->GetStaticMethodID(jclass1, "addAP", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;IIIII)V");
    jmethodID method_st = env->GetStaticMethodID(jclass1, "addST", "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;III)V");

    /* airodump-ng from Kali / upstream: dynamic-width ENC/CIPHER/AUTH (see airodump-ng.c). */
    if(off >= 2){
        char* mac_at = modern_ap_mac_field(buffer);
        if(mac_at != nullptr){
            if(parse_modern_ap_line(env, jclass1, method_ap, mac_at, off == 3)){
                free(buffer);
                return 0;
            }
        }
    }

    if( buffer[3]==':' || buffer[3]=='o' ){
        while(strlen(buffer)>0 && buffer[strlen(buffer)-1]=='\n'){
            buffer[strlen(buffer)-1] = '\0';
        }
        //Clear spaces
        for(i=123;i<(int)strlen(buffer);i++){
            if(buffer[i]==' ' && buffer[i+1]==' '){
                for(j=i;j<(int)strlen(buffer);j++){
                    buffer[j] = buffer[j+1];
                }
                i--;
            }
        }
        if(buffer[22]==':'){
            //st
            char st_mac[18], bssid[18], pwr_c[6], lost_c[7], frames_c[10], probes[100];
            int pwr, lost, frames;

            strncpy(st_mac, buffer+20, 17);
            st_mac[17]='\0';

            if(buffer[1]=='(') strcpy(bssid, "na"); //not associated
            else strncpy(bssid, buffer+1, 17);
            bssid[17]='\0';

            strncpy(pwr_c, buffer+37, 6);
            pwr_c[5]='\0';
            pwr = atoi(pwr_c);

            strncpy(lost_c, buffer+52, 6);
            lost_c[6]='\0';
            lost = atoi(lost_c);

            strncpy(frames_c, buffer+58, 9);
            frames_c[9]='\0';
            frames = atoi(frames_c);

            strncpy(probes, buffer+69, 100);
            probes[99] = '\0';

            jstring s1 = env->NewStringUTF(st_mac);
            jstring s2 = env->NewStringUTF(bssid);
            jstring s3 = env->NewStringUTF(probes);
            env->CallStaticVoidMethod(jclass1, method_st, s1, s2, s3, pwr, lost, frames);
        }else{
            //ap
            char bssid[18], pwr_c[6], beacons_c[10], data_c[10], ivs_c[6], ch_c[3], enc[5], cipher[5], auth[5], essid[192];
            int pwr, beacons, data, ivs, ch;
            char *ap = buffer;

            strncpy(bssid, ap+1, 17);
            bssid[17]='\0';

            strncpy(pwr_c, ap+18, 5);
            pwr_c[5]='\0';
            pwr = atoi(pwr_c);

            // Legacy only: off==1 means extra #/s column vs bundled hop (off==0). off 2/3 = modern path above.
            if(off == 1) ap += 4;

            strncpy(beacons_c, ap+23, 9);
            beacons_c[9]='\0';
            beacons = atoi(beacons_c);

            strncpy(data_c, ap+32, 9);
            data_c[9]='\0';
            data = atoi(data_c);

            strncpy(ivs_c, ap+41, 5);
            ivs_c[5]='\0';
            ivs = atoi(ivs_c);

            strncpy(ch_c, ap+48, 2);
            ch_c[2]='\0';
            ch = atoi(ch_c);

            strncpy(enc, ap+57, 4);
            if(enc[3]==' ') enc[3] = '\0';
            else enc[4] = '\0';

            strncpy(cipher, ap+62, 4);
            cipher[4]='\0';

            strncpy(auth, ap+69, 4);
            if(auth[3]==' ') auth[3] = '\0';
            else auth[4] = '\0';

            if(ap[74]!='<'){
                copy_essid_field(essid, ap+74, sizeof(essid));
            }else strcpy(essid, "<hidden>");

            jstring s1 = env->NewStringUTF(essid);
            jstring s2 = env->NewStringUTF(bssid);
            jstring s3 = env->NewStringUTF(enc);
            jstring s4 = env->NewStringUTF(cipher);
            jstring s5 = env->NewStringUTF(auth);
            env->CallStaticVoidMethod(jclass1, method_ap, s1, s2, s3, s4, s5, pwr, beacons, data, ivs, ch);
        }
    }
    free(buffer);
    return 0;
}
