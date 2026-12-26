/* SPDX-License-Identifier: GPL-2.0-only */
/*
 * Clean-room zero-dependency nl80211 vendor-command CLI for Wonder interfaces.
 * Uses raw AF_NETLINK / NETLINK_GENERIC sockets so it builds standalone with the Android NDK.
 *
 * Subcommands:
 *   wonder-init <ifname> set-freq <freq_mhz> [bw_mhz]
 *   wonder-init <ifname> set-bssid <0|1> [aa:bb:cc:dd:ee:ff]
 *   wonder-init <ifname> set-reg <CC>
 *   wonder-init <ifname> get-mac
 *   wonder-init <ifname> init [freq_mhz] [bw_mhz] [CC]
 */
#define _GNU_SOURCE
#include <errno.h>
#include <linux/genetlink.h>
#include <linux/netlink.h>
#include <linux/nl80211.h>
#include <net/if.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

/* Google OUI used by Wonder vendor commands (see wonder core.h: OUI_GOOGLE). */
#define WONDER_VENDOR_ID 0x001A11u

enum wonder_vendor_subcmd {
    WONDER_VEN_SUBCMD_SET_FREQUENCY = 0x1,
    WONDER_VEN_SUBCMD_SET_FILTER = 0x2,
    WONDER_VEN_SUBCMD_SET_REGULATORY = 0x4,
    WONDER_VEN_SUBCMD_GET_IF_MAC_ADDR = 0x5,
};

enum wonder_channel_attr {
    WONDER_ATTR_CHANNEL_FREQ = 1,
    WONDER_ATTR_CHANNEL_BW = 2,
};

enum wonder_channel_bw {
    WONDER_BW_20 = 0,
    WONDER_BW_40 = 1,
    WONDER_BW_80 = 2,
    WONDER_BW_160 = 3,
    WONDER_BW_320 = 4,
};

enum wonder_filter_top_attr {
    WONDER_ATTR_TOP_FILTER_TYPE = 1,
    WONDER_ATTR_TOP_FILTER_PARAMS = 2,
};

enum wonder_filter_type {
    WONDER_FILTER_TYPE_BSSID = 0,
};

enum wonder_filter_attr {
    WONDER_ATTR_FILTER_BSSID_ENABLED = 1,
    WONDER_ATTR_FILTER_BSSID_ADDR = 2,
};

enum wonder_reg_attr {
    WONDER_ATTR_REG_COUNTRY_CODE = 1,
};

enum wonder_if_addr_attr {
    WONDER_ATTR_IF_ADDR_MAC_ADDR = 1,
};

struct nl_buf {
    uint8_t data[4096];
    size_t len;
};

static struct nlmsghdr *nl_begin(struct nl_buf *buf, uint16_t type, uint16_t flags, uint32_t seq, uint8_t cmd) {
    memset(buf, 0, sizeof(*buf));
    struct nlmsghdr *nlh = (struct nlmsghdr *)buf->data;
    nlh->nlmsg_type = type;
    nlh->nlmsg_flags = flags;
    nlh->nlmsg_seq = seq;
    nlh->nlmsg_pid = (uint32_t)getpid();
    struct genlmsghdr *gh = (struct genlmsghdr *)(buf->data + NLMSG_HDRLEN);
    gh->cmd = cmd;
    gh->version = 1;
    buf->len = NLMSG_HDRLEN + GENL_HDRLEN;
    return nlh;
}

static int nl_put_attr(struct nl_buf *buf, uint16_t type, const void *payload, size_t payload_len) {
    size_t aligned = NLA_ALIGN(NLA_HDRLEN + payload_len);
    if (buf->len + aligned > sizeof(buf->data)) {
        return -EMSGSIZE;
    }
    struct nlattr *na = (struct nlattr *)(buf->data + buf->len);
    na->nla_type = type;
    na->nla_len = (uint16_t)(NLA_HDRLEN + payload_len);
    if (payload && payload_len > 0) {
        memcpy(buf->data + buf->len + NLA_HDRLEN, payload, payload_len);
    }
    buf->len += aligned;
    return 0;
}

static size_t nl_nest_start(struct nl_buf *buf, uint16_t type) {
    size_t off = buf->len;
    if (off + NLA_HDRLEN > sizeof(buf->data)) {
        return 0;
    }
    struct nlattr *na = (struct nlattr *)(buf->data + off);
    na->nla_type = type;
    na->nla_len = NLA_HDRLEN;
    buf->len += NLA_HDRLEN;
    return off;
}

static void nl_nest_end(struct nl_buf *buf, size_t off) {
    struct nlattr *na = (struct nlattr *)(buf->data + off);
    na->nla_len = (uint16_t)(buf->len - off);
}

static int nl_open(void) {
    int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC, NETLINK_GENERIC);
    if (fd < 0) {
        perror("socket(NETLINK_GENERIC)");
        return -1;
    }
    struct sockaddr_nl local = {0};
    local.nl_family = AF_NETLINK;
    local.nl_pid = (uint32_t)getpid();
    if (bind(fd, (struct sockaddr *)&local, sizeof(local)) < 0) {
        perror("bind(netlink)");
        close(fd);
        return -1;
    }
    return fd;
}

static int nl_exchange(int fd, struct nl_buf *req, uint8_t *resp, size_t resp_cap, size_t *resp_len) {
    struct nlmsghdr *nlh = (struct nlmsghdr *)req->data;
    nlh->nlmsg_len = (uint32_t)req->len;

    struct sockaddr_nl kernel = {0};
    kernel.nl_family = AF_NETLINK;

    if (sendto(fd, req->data, req->len, 0, (struct sockaddr *)&kernel, sizeof(kernel)) < 0) {
        perror("sendto(netlink)");
        return -errno;
    }

    size_t total = 0;
    for (;;) {
        uint8_t tmp[4096];
        ssize_t n = recv(fd, tmp, sizeof(tmp), 0);
        if (n < 0) {
            if (errno == EINTR) continue;
            perror("recv(netlink)");
            return -errno;
        }
        for (struct nlmsghdr *m = (struct nlmsghdr *)tmp; NLMSG_OK(m, (unsigned int)n); m = NLMSG_NEXT(m, n)) {
            if (m->nlmsg_type == NLMSG_ERROR) {
                struct nlmsgerr *err = (struct nlmsgerr *)NLMSG_DATA(m);
                if (resp_len) *resp_len = total;
                return err->error;
            }
            if (m->nlmsg_type == NLMSG_DONE) {
                if (resp_len) *resp_len = total;
                return 0;
            }
            if (resp && total + m->nlmsg_len <= resp_cap) {
                memcpy(resp + total, m, m->nlmsg_len);
                total += m->nlmsg_len;
            }
            if (!(nlh->nlmsg_flags & NLM_F_MULTI) && m->nlmsg_type != NLMSG_NOOP) {
                /* Wait for trailing ACK when NLM_F_ACK is set. */
                if (!(nlh->nlmsg_flags & NLM_F_ACK)) {
                    if (resp_len) *resp_len = total;
                    return 0;
                }
            }
        }
    }
}

static int resolve_nl80211_family(int fd) {
    struct nl_buf req;
    nl_begin(&req, GENL_ID_CTRL, NLM_F_REQUEST | NLM_F_ACK, 1, CTRL_CMD_GETFAMILY);
    const char name[] = "nl80211";
    nl_put_attr(&req, CTRL_ATTR_FAMILY_NAME, name, sizeof(name));

    uint8_t resp[4096];
    size_t resp_len = 0;
    int rc = nl_exchange(fd, &req, resp, sizeof(resp), &resp_len);
    if (rc < 0) {
        fprintf(stderr, "resolve nl80211 failed: %s\n", strerror(-rc));
        return rc;
    }
    int rem = (int)resp_len;
    for (struct nlmsghdr *m = (struct nlmsghdr *)resp; NLMSG_OK(m, (unsigned int)rem); m = NLMSG_NEXT(m, rem)) {
        if (m->nlmsg_len < NLMSG_HDRLEN + GENL_HDRLEN) continue;
        uint8_t *attr_ptr = (uint8_t *)m + NLMSG_HDRLEN + GENL_HDRLEN;
        int attr_len = (int)m->nlmsg_len - (NLMSG_HDRLEN + GENL_HDRLEN);
        for (struct nlattr *a = (struct nlattr *)attr_ptr;
             attr_len >= (int)NLA_HDRLEN && a->nla_len >= NLA_HDRLEN && a->nla_len <= attr_len; ) {
            if ((a->nla_type & NLA_TYPE_MASK) == CTRL_ATTR_FAMILY_ID && a->nla_len >= NLA_HDRLEN + 2) {
                uint16_t fam = 0;
                memcpy(&fam, (uint8_t *)a + NLA_HDRLEN, 2);
                return (int)fam;
            }
            int step = NLA_ALIGN(a->nla_len);
            if (step <= 0 || step > attr_len) break;
            a = (struct nlattr *)((uint8_t *)a + step);
            attr_len -= step;
        }
    }
    return -ENOENT;
}

static int send_vendor(int fd, int fam, uint32_t ifindex, uint32_t subcmd,
                       const uint8_t *vendor_data, size_t vendor_len,
                       uint8_t *resp, size_t resp_cap, size_t *resp_len) {
    struct nl_buf req;
    uint32_t vid = WONDER_VENDOR_ID;
    nl_begin(&req, (uint16_t)fam, NLM_F_REQUEST | NLM_F_ACK, 2, NL80211_CMD_VENDOR);
    nl_put_attr(&req, NL80211_ATTR_IFINDEX, &ifindex, sizeof(ifindex));
    nl_put_attr(&req, NL80211_ATTR_VENDOR_ID, &vid, sizeof(vid));
    nl_put_attr(&req, NL80211_ATTR_VENDOR_SUBCMD, &subcmd, sizeof(subcmd));
    if (vendor_data && vendor_len > 0) {
        nl_put_attr(&req, NL80211_ATTR_VENDOR_DATA, vendor_data, vendor_len);
    }
    return nl_exchange(fd, &req, resp, resp_cap, resp_len);
}

static int parse_bw_mhz(const char *s, uint16_t *out) {
    int bw = atoi(s);
    switch (bw) {
        case 20: *out = WONDER_BW_20; return 0;
        case 40: *out = WONDER_BW_40; return 0;
        case 80: *out = WONDER_BW_80; return 0;
        case 160: *out = WONDER_BW_160; return 0;
        case 320: *out = WONDER_BW_320; return 0;
        default: return -EINVAL;
    }
}

static int parse_mac(const char *s, uint8_t mac[6]) {
    unsigned int b[6];
    if (sscanf(s, "%02x:%02x:%02x:%02x:%02x:%02x", &b[0], &b[1], &b[2], &b[3], &b[4], &b[5]) != 6) {
        return -EINVAL;
    }
    for (int i = 0; i < 6; i++) mac[i] = (uint8_t)b[i];
    return 0;
}

static int cmd_set_freq(int fd, int fam, uint32_t ifindex, uint32_t freq, uint16_t bw) {
    struct nl_buf v = {0};
    nl_put_attr(&v, WONDER_ATTR_CHANNEL_FREQ, &freq, sizeof(freq));
    nl_put_attr(&v, WONDER_ATTR_CHANNEL_BW, &bw, sizeof(bw));
    int rc = send_vendor(fd, fam, ifindex, WONDER_VEN_SUBCMD_SET_FREQUENCY, v.data, v.len, NULL, 0, NULL);
    if (rc < 0) fprintf(stderr, "set-freq(%u, bw=%u) failed: %s\n", freq, bw, strerror(-rc));
    return rc;
}

static int cmd_set_reg(int fd, int fam, uint32_t ifindex, const char *cc) {
    if (strlen(cc) != 2) return -EINVAL;
    char zcc[3] = { cc[0], cc[1], '\0' };
    struct nl_buf v = {0};
    nl_put_attr(&v, WONDER_ATTR_REG_COUNTRY_CODE, zcc, sizeof(zcc));
    int rc = send_vendor(fd, fam, ifindex, WONDER_VEN_SUBCMD_SET_REGULATORY, v.data, v.len, NULL, 0, NULL);
    if (rc < 0) fprintf(stderr, "set-reg(%s) failed: %s\n", zcc, strerror(-rc));
    return rc;
}

static int cmd_set_bssid(int fd, int fam, uint32_t ifindex, uint8_t enabled, const uint8_t mac[6]) {
    struct nl_buf v = {0};
    uint32_t ftype = WONDER_FILTER_TYPE_BSSID;
    nl_put_attr(&v, WONDER_ATTR_TOP_FILTER_TYPE, &ftype, sizeof(ftype));
    size_t nest = nl_nest_start(&v, WONDER_ATTR_TOP_FILTER_PARAMS);
    nl_put_attr(&v, WONDER_ATTR_FILTER_BSSID_ENABLED, &enabled, sizeof(enabled));
    if (enabled && mac) {
        nl_put_attr(&v, WONDER_ATTR_FILTER_BSSID_ADDR, mac, 6);
    }
    nl_nest_end(&v, nest);
    int rc = send_vendor(fd, fam, ifindex, WONDER_VEN_SUBCMD_SET_FILTER, v.data, v.len, NULL, 0, NULL);
    if (rc < 0) fprintf(stderr, "set-bssid failed: %s\n", strerror(-rc));
    return rc;
}

static int cmd_get_mac(int fd, int fam, uint32_t ifindex) {
    uint8_t resp[4096];
    size_t resp_len = 0;
    int rc = send_vendor(fd, fam, ifindex, WONDER_VEN_SUBCMD_GET_IF_MAC_ADDR, NULL, 0, resp, sizeof(resp), &resp_len);
    if (rc < 0) {
        fprintf(stderr, "get-mac failed: %s\n", strerror(-rc));
        return rc;
    }
    int rem = (int)resp_len;
    for (struct nlmsghdr *m = (struct nlmsghdr *)resp; NLMSG_OK(m, (unsigned int)rem); m = NLMSG_NEXT(m, rem)) {
        if (m->nlmsg_len < NLMSG_HDRLEN + GENL_HDRLEN) continue;
        uint8_t *p = (uint8_t *)m + NLMSG_HDRLEN + GENL_HDRLEN;
        int plen = (int)m->nlmsg_len - (NLMSG_HDRLEN + GENL_HDRLEN);
        for (struct nlattr *a = (struct nlattr *)p;
             plen >= (int)NLA_HDRLEN && a->nla_len >= NLA_HDRLEN && a->nla_len <= plen; ) {
            if ((a->nla_type & NLA_TYPE_MASK) == NL80211_ATTR_VENDOR_DATA) {
                uint8_t *vp = (uint8_t *)a + NLA_HDRLEN;
                int vlen = (int)a->nla_len - NLA_HDRLEN;
                for (struct nlattr *va = (struct nlattr *)vp;
                     vlen >= (int)NLA_HDRLEN && va->nla_len >= NLA_HDRLEN && va->nla_len <= vlen; ) {
                    if ((va->nla_type & NLA_TYPE_MASK) == WONDER_ATTR_IF_ADDR_MAC_ADDR && va->nla_len >= NLA_HDRLEN + 6) {
                        uint8_t *mac = (uint8_t *)va + NLA_HDRLEN;
                        printf("%02x:%02x:%02x:%02x:%02x:%02x\n",
                               mac[0], mac[1], mac[2], mac[3], mac[4], mac[5]);
                        return 0;
                    }
                    int vstep = NLA_ALIGN(va->nla_len);
                    if (vstep <= 0 || vstep > vlen) break;
                    va = (struct nlattr *)((uint8_t *)va + vstep);
                    vlen -= vstep;
                }
            }
            int step = NLA_ALIGN(a->nla_len);
            if (step <= 0 || step > plen) break;
            a = (struct nlattr *)((uint8_t *)a + step);
            plen -= step;
        }
    }
    return -ENOENT;
}

static void usage(const char *prog) {
    fprintf(stderr,
            "usage:\n"
            "  %s <ifname> set-freq <freq_mhz> [bw_mhz]\n"
            "  %s <ifname> set-bssid <0|1> [aa:bb:cc:dd:ee:ff]\n"
            "  %s <ifname> set-reg <CC>\n"
            "  %s <ifname> get-mac\n"
            "  %s <ifname> init [freq_mhz] [bw_mhz] [CC]\n",
            prog, prog, prog, prog, prog);
}

int main(int argc, char **argv) {
    if (argc < 3) {
        usage(argv[0]);
        return 2;
    }
    const char *ifname = argv[1];
    const char *sub = argv[2];
    uint32_t ifindex = if_nametoindex(ifname);
    if (ifindex == 0) {
        fprintf(stderr, "interface not found: %s\n", ifname);
        return 1;
    }
    int fd = nl_open();
    if (fd < 0) return 1;
    int fam = resolve_nl80211_family(fd);
    if (fam < 0) {
        close(fd);
        return 1;
    }

    int rc = 0;
    if (strcmp(sub, "set-freq") == 0) {
        if (argc < 4) { usage(argv[0]); rc = -EINVAL; }
        else {
            uint32_t freq = (uint32_t)strtoul(argv[3], NULL, 10);
            uint16_t bw = WONDER_BW_80;
            if (argc >= 5) rc = parse_bw_mhz(argv[4], &bw);
            if (rc == 0) rc = cmd_set_freq(fd, fam, ifindex, freq, bw);
        }
    } else if (strcmp(sub, "set-reg") == 0) {
        if (argc < 4) { usage(argv[0]); rc = -EINVAL; }
        else rc = cmd_set_reg(fd, fam, ifindex, argv[3]);
    } else if (strcmp(sub, "set-bssid") == 0) {
        if (argc < 4) { usage(argv[0]); rc = -EINVAL; }
        else {
            uint8_t en = (uint8_t)(atoi(argv[3]) ? 1 : 0);
            uint8_t mac[6] = {0};
            if (en) {
                if (argc < 5) { usage(argv[0]); rc = -EINVAL; }
                else rc = parse_mac(argv[4], mac);
            }
            if (rc == 0) rc = cmd_set_bssid(fd, fam, ifindex, en, en ? mac : NULL);
        }
    } else if (strcmp(sub, "get-mac") == 0) {
        rc = cmd_get_mac(fd, fam, ifindex);
    } else if (strcmp(sub, "init") == 0) {
        uint32_t freq = (argc >= 4) ? (uint32_t)strtoul(argv[3], NULL, 10) : 5745u;
        uint16_t bw = WONDER_BW_80;
        if (argc >= 5) rc = parse_bw_mhz(argv[4], &bw);
        const char *cc = (argc >= 6) ? argv[5] : "US";
        if (rc == 0) rc = cmd_set_reg(fd, fam, ifindex, cc);
        if (rc == 0) rc = cmd_set_freq(fd, fam, ifindex, freq, bw);
    } else {
        usage(argv[0]);
        rc = -EINVAL;
    }

    close(fd);
    return rc < 0 ? 1 : 0;
}
