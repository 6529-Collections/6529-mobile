#pragma once
#include <stdint.h>
int64_t core6529_reader_v2(int64_t id, int32_t op);
typedef struct { uint8_t bytes[224]; } Core6529RouteV1;
int32_t core6529_reader_matches_v1(int64_t id, Core6529RouteV1 route);
