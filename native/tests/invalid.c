#include "silex.h"

const sx_backend *silex_backend(uint32_t abi, uint32_t host_size) {
    (void)abi;
    (void)host_size;
    static const sx_backend invalid = {
        .size = offsetof(sx_backend, open), .abi = SX_ABI, .id = "short"};
    return &invalid;
}
