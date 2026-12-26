// SPDX-License-Identifier: GPL-2.0-only
/*
 * Clean-room DT-free Wonder component bridge & /proc/sys/net/wonder/wonder_enable sysctl.
 * Creates the platform device "qcom,cnss-vendor-wlan-wonder" without touching stock CNSS2,
 * and exposes the sysctl flag MiShare 5.4.4 reads before enabling its native AirDrop UI.
 */
#include <linux/component.h>
#include <linux/module.h>
#include <linux/mutex.h>
#include <linux/platform_device.h>
#include <linux/sysctl.h>

#define PROVIDER_NAME "qcom,cnss-vendor-wlan-wonder"

static DEFINE_MUTEX(bridge_lock);
static struct platform_device *provider_dev;
static const void *active_priv;
static bool component_added;
static int wonder_enable;
static struct ctl_table_header *wonder_sysctl_hdr;

static struct ctl_table wonder_sysctl_table[] = {
	{
		.procname = "wonder_enable",
		.data = &wonder_enable,
		.maxlen = sizeof(int),
		.mode = 0644,
		.proc_handler = proc_dointvec_minmax,
		.extra1 = SYSCTL_ZERO,
		.extra2 = SYSCTL_ONE,
	},
	{}
};

static int provider_bind(struct device *dev, struct device *master, void *data)
{
	dev_info(dev, "hc_wonder_bridge: bound to master %s\n", dev_name(master));
	return 0;
}

static void provider_unbind(struct device *dev, struct device *master, void *data)
{
	dev_info(dev, "hc_wonder_bridge: unbound from master %s\n", dev_name(master));
}

static const struct component_ops provider_ops = {
	.bind = provider_bind,
	.unbind = provider_unbind,
};

int hc_wonder_set_priv_data(const void *priv)
{
	int ret = 0;

	mutex_lock(&bridge_lock);
	if (!provider_dev) {
		ret = -ENODEV;
		goto out;
	}
	if (priv) {
		if (active_priv) {
			ret = active_priv == priv ? 0 : -EBUSY;
			goto out;
		}
		platform_set_drvdata(provider_dev, (void *)priv);
		ret = component_add(&provider_dev->dev, &provider_ops);
		if (ret) {
			platform_set_drvdata(provider_dev, NULL);
			goto out;
		}
		component_added = true;
		active_priv = priv;
	} else {
		if (component_added)
			component_del(&provider_dev->dev, &provider_ops);
		component_added = false;
		active_priv = NULL;
		platform_set_drvdata(provider_dev, NULL);
	}
out:
	mutex_unlock(&bridge_lock);
	return ret;
}
EXPORT_SYMBOL_GPL(hc_wonder_set_priv_data);

static int __init hc_wonder_bridge_init(void)
{
	int ret;

	provider_dev = platform_device_alloc(PROVIDER_NAME, PLATFORM_DEVID_NONE);
	if (!provider_dev)
		return -ENOMEM;
	ret = platform_device_add(provider_dev);
	if (ret) {
		platform_device_put(provider_dev);
		provider_dev = NULL;
		return ret;
	}
	wonder_sysctl_hdr = register_sysctl("net/wonder", wonder_sysctl_table);
	if (!wonder_sysctl_hdr)
		pr_warn("hc_wonder_bridge: failed to register /proc/sys/net/wonder/wonder_enable\n");
	pr_info("hc_wonder_bridge: initialized %s\n", PROVIDER_NAME);
	return 0;
}

static void __exit hc_wonder_bridge_exit(void)
{
	if (wonder_sysctl_hdr) {
		unregister_sysctl_table(wonder_sysctl_hdr);
		wonder_sysctl_hdr = NULL;
	}
	hc_wonder_set_priv_data(NULL);
	if (provider_dev) {
		platform_device_unregister(provider_dev);
		provider_dev = NULL;
	}
}

module_init(hc_wonder_bridge_init);
module_exit(hc_wonder_bridge_exit);
MODULE_LICENSE("GPL");
MODULE_DESCRIPTION("HyperChanger DT-free Wonder component bridge and sysctl provider");
