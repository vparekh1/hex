// Android resolves the explicit, optional libcdsprpc.so dependency in the
// dedicated NPU process. No runtime plugin search or host dlopen.
#include "htp-drv.h"
#include <cstdlib>

int htpdrv_get_arch(int domain, int *arch) {
    if (!remote_handle_control) return AEE_EUNSUPPORTEDAPI;
    remote_dsp_capability info{};
    info.domain = domain;
    info.attribute_ID = ARCH_VER;
    const int err = remote_handle_control(DSPRPC_GET_DSP_INFO, &info, sizeof(info));
    if (err) return err;
    const unsigned value = info.capability & 255;
    *arch = int(10 * (value >> 4) + (value & 15));
    return AEE_SUCCESS;
}

std::string htp_lib_dir() {
    const char *dir = getenv("GGML_HEXAGON_LIBHTP_DIR");
    return dir ? dir : "";
}

int htpdrv_init() {
    int arch = 0;
    if (!remote_session_control || !remote_handle64_control || !fastrpc_mmap ||
        !fastrpc_munmap || htp_lib_dir().empty() ||
        htpdrv_get_arch(CDSP_DOMAIN_ID, &arch) != AEE_SUCCESS || arch != 81) {
        return AEE_EUNSUPPORTEDAPI;
    }
    return AEE_SUCCESS;
}

bool htpdrv_has_read_noblock() { return false; }

int htpdrv_set_dsp_search_path(int id, const std::string &path, const char *) {
    if (path != htp_lib_dir() || path.empty()) return AEE_EUNSUPPORTEDAPI;
    fastrpc_manage_dsp_lib_path config{};
    config.effec_domain_id = id;
    config.type = FASTRPC_SET_PATH;
    config.path = const_cast<char *>(path.c_str());
    config.pathlen = path.size() + 1;
    return remote_session_control(FASTRPC_MANAGE_DSP_LIBRARY_PATH, &config, sizeof(config));
}

void htpdrv_set_dsp_env_path(const std::string &path, const char *) {
    if (!path.empty() && path == htp_lib_dir()) {
        setenv("ADSP_LIBRARY_PATH", path.c_str(), 1);
        setenv("CDSP_LIBRARY_PATH", path.c_str(), 1);
    }
}
