// Rust's Android std::thread uses prctl(PR_SET_NAME) for worker labels.
// Thread names are optional. Keep the keyboard free of process-control
// imports, denying every request locally without calling the OS.
#include <errno.h>

__attribute__((visibility("hidden")))
int __wrap_prctl(int option, ...) {
    (void)option;
    errno = ENOSYS;
    return -1;
}
