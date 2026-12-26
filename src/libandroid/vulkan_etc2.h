#ifndef VULKAN_ETC2_H
#define VULKAN_ETC2_H

#include <vulkan/vulkan.h>

/* for vkCreateDevice(): the info without the feature the host lacks; etc2_device_created() with the result undoes it */
struct etc2_device_info {
	VkBool32 *feature; /* cleared in the app's struct */
	VkPhysicalDeviceFeatures features;
};
void etc2_prepare_device(VkPhysicalDevice pdev, VkDeviceCreateInfo *info, struct etc2_device_info *saved);
void etc2_device_created(VkPhysicalDevice pdev, const struct etc2_device_info *saved, VkResult result, VkDevice device);
void etc2_device_destroyed(VkDevice device);

/* our function for `name`, NULL if there is none; that of a device only if it needs them */
PFN_vkVoidFunction etc2_instance_proc(const char *name);
PFN_vkVoidFunction etc2_device_proc(VkDevice device, const char *name);

#endif
