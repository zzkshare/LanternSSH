#pragma once
#include <stdlib.h>

// The caller frees the returned UTF-8 JSON string with free().
char *LanternCall(const char *request);
