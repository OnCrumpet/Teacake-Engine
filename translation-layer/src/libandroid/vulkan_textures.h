#ifndef VULKAN_TEXTURES_H
#define VULKAN_TEXTURES_H

#include <vulkan/vulkan.h>

/* for vkCreateDevice(): the info without the features the host lacks; texture_device_created() with the result undoes it */
struct texture_device_info {
	VkPhysicalDeviceFeatures features;
	VkPhysicalDeviceFeatures *features2; /* the app's own struct, and what it asked for */
	VkBool32 features2_etc2, features2_astc;
};
void texture_prepare_device(VkPhysicalDevice pdev, VkDeviceCreateInfo *info, struct texture_device_info *saved);
void texture_device_created(VkPhysicalDevice pdev, const struct texture_device_info *saved, VkResult result, VkDevice device);
void texture_device_destroyed(VkDevice device);

/* our function for `name`, NULL if there is none; that of a device only if it needs them */
PFN_vkVoidFunction texture_instance_proc(const char *name);
PFN_vkVoidFunction texture_device_proc(VkDevice device, const char *name);

#endif
