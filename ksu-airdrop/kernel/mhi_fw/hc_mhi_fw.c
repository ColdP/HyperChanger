// SPDX-License-Identifier: GPL-2.0-only
/*
 * Clean-room CNSS2 MHI firmware pre-allocation reset helper for SM8850 (pandora).
 *
 * When switching from the stock peach amss20.bin to a larger PASSTHRU-capable firmware
 * image at runtime, cnss2 can reuse the boot-time FBC pre-allocated buffer and overrun it
 * inside mhi_firmware_copy. This module attaches a kprobe on cnss_pci_start_mhi (or
 * user-specified target symbol) so operators can clear img_pre_alloc before the larger
 * firmware is copied. Symbol offsets are supplied via module parameters derived from the
 * running kernel's cnss2.ko rather than hardcoded opaque magic numbers.
 */
#include <linux/kernel.h>
#include <linux/kprobes.h>
#include <linux/module.h>
#include <linux/version.h>

static char *target_sym = "cnss_pci_start_mhi";
module_param(target_sym, charp, 0444);
MODULE_PARM_DESC(target_sym, "CNSS2 MHI start symbol to probe");

static int pre_alloc_offset = -1;
module_param(pre_alloc_offset, int, 0644);
MODULE_PARM_DESC(pre_alloc_offset, "Byte offset of fw_mem/img_pre_alloc flag in arg0 (-1 disables write)");

static bool reset_armed;
module_param(reset_armed, bool, 0644);
MODULE_PARM_DESC(reset_armed, "Set true before loading larger amss20.bin to clear pre-alloc once");

static unsigned long probe_hits;
module_param(probe_hits, ulong, 0444);

static int hc_mhi_pre_handler(struct kprobe *p, struct pt_regs *regs)
{
	void *ctx = (void *)regs->regs[0];

	probe_hits++;
	if (!READ_ONCE(reset_armed) || !ctx || pre_alloc_offset < 0)
		return 0;

	WRITE_ONCE(*(u8 *)((u8 *)ctx + pre_alloc_offset), 0);
	WRITE_ONCE(reset_armed, false);
	pr_info("hc_mhi_fw: cleared img_pre_alloc at +%d on %s\n", pre_alloc_offset, p->symbol_name);
	return 0;
}

static struct kprobe mhi_kp = {
	.pre_handler = hc_mhi_pre_handler,
};

static int __init hc_mhi_fw_init(void)
{
	int ret;

	mhi_kp.symbol_name = target_sym;
	ret = register_kprobe(&mhi_kp);
	if (ret < 0) {
		pr_warn("hc_mhi_fw: kprobe(%s) unavailable (%d); loaded passive\n", target_sym, ret);
		mhi_kp.symbol_name = NULL;
		return 0;
	}
	pr_info("hc_mhi_fw: armed probe on %s (offset=%d)\n", target_sym, pre_alloc_offset);
	return 0;
}

static void __exit hc_mhi_fw_exit(void)
{
	if (mhi_kp.symbol_name) {
		unregister_kprobe(&mhi_kp);
		mhi_kp.symbol_name = NULL;
	}
}

module_init(hc_mhi_fw_init);
module_exit(hc_mhi_fw_exit);
MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("HyperChanger CNSS2 MHI firmware pre-allocation reset helper");
