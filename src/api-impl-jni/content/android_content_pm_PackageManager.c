#include <dlfcn.h>

#include <vulkan/vulkan.h>

#include <glib.h>

#include "../defines.h"
#include "../util.h"

#include "../generated_headers/android_content_pm_PackageManager.h"

/* AOSP: the version in the device's android.hardware.vulkan.version-*.xml. The loader is opened here only, most apps
 * never use Vulkan. */
JNIEXPORT jint JNICALL Java_android_content_pm_PackageManager_nativeGetVulkanVersion(JNIEnv *env, jclass class)
{
	void *loader = dlopen("libvulkan.so.1", RTLD_LAZY | RTLD_LOCAL);
	if (!loader)
		return 0;
	PFN_vkGetInstanceProcAddr get_proc = (PFN_vkGetInstanceProcAddr)dlsym(loader, "vkGetInstanceProcAddr");
	PFN_vkCreateInstance create_instance = get_proc ? (PFN_vkCreateInstance)get_proc(NULL, "vkCreateInstance") : NULL;
	VkApplicationInfo app_info = {.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion = VK_API_VERSION_1_0};
	VkInstanceCreateInfo info = {.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo = &app_info};
	VkInstance instance;
	uint32_t version = 0;
	if (create_instance && create_instance(&info, NULL, &instance) == VK_SUCCESS) {
		PFN_vkEnumeratePhysicalDevices enumerate = (PFN_vkEnumeratePhysicalDevices)get_proc(instance, "vkEnumeratePhysicalDevices");
		PFN_vkGetPhysicalDeviceProperties get_properties = (PFN_vkGetPhysicalDeviceProperties)get_proc(instance, "vkGetPhysicalDeviceProperties");
		PFN_vkDestroyInstance destroy_instance = (PFN_vkDestroyInstance)get_proc(instance, "vkDestroyInstance");
		uint32_t count = 0;
		enumerate(instance, &count, NULL);
		VkPhysicalDevice *devices = g_new0(VkPhysicalDevice, count + 1);
		if (count && enumerate(instance, &count, devices) < 0)
			count = 0;
		for (uint32_t i = 0; i < count; i++) {
			VkPhysicalDeviceProperties properties;
			get_properties(devices[i], &properties);
			version = MAX(version, properties.apiVersion);
		}
		g_free(devices);
		destroy_instance(instance, NULL);
	}
	dlclose(loader);
	return version & ~0xfffu;
}
