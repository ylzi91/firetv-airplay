/*
 * Backend "dnssd" di UxPlay per Android: non annuncia nulla da sé, prepara soltanto i record TXT.
 * L'annuncio lo fa NsdManager dal lato Kotlin; la richiesta GET /info di UxPlay legge gli stessi record.
 * Chiavi, ordine e valori seguono lib/dns_sd/dns_sd.c di UxPlay (commit dcbeb07).
 */
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "dnssd.h"
#include "dnssdint.h"
#include "global.h"
#include "utils.h"

typedef struct {
    unsigned char bytes[1024];
    int length;
} txt_record_t;

typedef struct {
    txt_record_t raop;
    txt_record_t airplay;
} dnssd_private_t;

/* formato DNS-SD: un byte di lunghezza seguito da "chiave=valore" */
static int txt_add(txt_record_t *record, const char *key, const char *value) {
    size_t entry = strlen(key) + 1 + strlen(value);
    if (entry > 255 || record->length + entry + 2 > sizeof(record->bytes)) {
        return -1;
    }
    record->bytes[record->length++] = (unsigned char) entry;
    record->length += sprintf((char *) record->bytes + record->length, "%s=%s", key, value);
    return 0;
}

static dnssd_private_t *private_of(dnssd_t *dnssd) {
    assert(dnssd);
    assert(dnssd->dnssd_private);
    return (dnssd_private_t *) dnssd->dnssd_private;
}

void *dnssd_private_init(dnssd_t *dnssd_public, int *error) {
    (void) dnssd_public;
    dnssd_private_t *dnssd = calloc(1, sizeof(dnssd_private_t));
    if (error) *error = dnssd ? DNSSD_ERROR_NOERROR : DNSSD_ERROR_OUTOFMEM;
    return dnssd;
}

void dnssd_private_destroy(void *dnssd_private) {
    free(dnssd_private);
}

void dnssd_private_unregister(void *dnssd_private) {
    (void) dnssd_private;
}

int dnssd_register_raop(dnssd_t *dnssd, unsigned short port) {
    (void) port;
    txt_record_t *txt = &private_of(dnssd)->raop;
    char features[22];
    const char *pw = dnssd->pin_pw ? "true" : "false";
    const char *sf = dnssd->pin_pw ? "0x8c" : RAOP_SF; /* bit 0x08: serve il PIN */
    assert(dnssd->pk); /* impostata da raop_set_dnssd */
    snprintf(features, sizeof(features), "0x%X,0x%X", dnssd->features1, dnssd->features2);
    txt->length = 0;
    return txt_add(txt, "ch", RAOP_CH) || txt_add(txt, "cn", RAOP_CN) || txt_add(txt, "da", RAOP_DA)
        || txt_add(txt, "et", RAOP_ET) || txt_add(txt, "vv", RAOP_VV) || txt_add(txt, "ft", features)
        || txt_add(txt, "am", GLOBAL_MODEL) || txt_add(txt, "md", RAOP_MD) || txt_add(txt, "rhd", RAOP_RHD)
        || txt_add(txt, "pw", pw) || txt_add(txt, "sf", sf) || txt_add(txt, "sr", RAOP_SR)
        || txt_add(txt, "ss", RAOP_SS) || txt_add(txt, "sv", RAOP_SV) || txt_add(txt, "tp", RAOP_TP)
        || txt_add(txt, "txtvers", RAOP_TXTVERS) || txt_add(txt, "vs", RAOP_VS) || txt_add(txt, "vn", RAOP_VN)
        || txt_add(txt, "pk", dnssd->pk);
}

int dnssd_register_airplay(dnssd_t *dnssd, unsigned short port) {
    (void) port;
    txt_record_t *txt = &private_of(dnssd)->airplay;
    char features[22];
    char device_id[3 * MAX_HWADDR_LEN];
    assert(dnssd->pk);
    if (utils_hwaddr_airplay(device_id, sizeof(device_id), dnssd->hw_addr, dnssd->hw_addr_len) < 0) {
        return -1;
    }
    snprintf(features, sizeof(features), "0x%X,0x%X", dnssd->features1, dnssd->features2);
    txt->length = 0;
    return txt_add(txt, "deviceid", device_id) || txt_add(txt, "features", features)
        || txt_add(txt, "pw", dnssd->pin_pw ? "true" : "false") || txt_add(txt, "flags", "0x4")
        || txt_add(txt, "model", GLOBAL_MODEL)
        || txt_add(txt, "pk", dnssd->pk) || txt_add(txt, "pi", AIRPLAY_PI)
        || txt_add(txt, "srcvers", AIRPLAY_SRCVERS) || txt_add(txt, "vv", AIRPLAY_VV);
}

const char *dnssd_get_raop_txt(dnssd_t *dnssd, int *length) {
    txt_record_t *txt = &private_of(dnssd)->raop;
    *length = txt->length;
    return (const char *) txt->bytes;
}

const char *dnssd_get_airplay_txt(dnssd_t *dnssd, int *length) {
    txt_record_t *txt = &private_of(dnssd)->airplay;
    *length = txt->length;
    return (const char *) txt->bytes;
}

void dnssd_unregister_raop(dnssd_t *dnssd) {
    private_of(dnssd)->raop.length = 0;
}

void dnssd_unregister_airplay(dnssd_t *dnssd) {
    private_of(dnssd)->airplay.length = 0;
}

int dnssd_get_service_fd(dnssd_t *dnssd, int service) {
    (void) dnssd;
    (void) service;
    return -1;
}

int dnssd_process_service(dnssd_t *dnssd, int service) {
    (void) dnssd;
    (void) service;
    return 0;
}

void dnssd_error_text(int *error, const char *appname) {
    (void) error;
    (void) appname;
}
