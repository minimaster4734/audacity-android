/* TEST DOUBLE ONLY: the Android version comes from MOCK_SDK. */
#pragma once
#include <stdlib.h>
#include <string.h>
#define PROP_VALUE_MAX 92
static inline int __system_property_get(const char *name, char *value)
{
    const char *sdk = getenv("MOCK_SDK");
    (void)name;
    strcpy(value, sdk ? sdk : "24");
    return (int)strlen(value);
}
