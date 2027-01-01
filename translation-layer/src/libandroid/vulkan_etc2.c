/*
 * ETC2 and EAC textures for Vulkan on graphics cards that can't read them, which are nearly all of a PC. Every Android
 * device with Vulkan has them, and apps bring their pictures in nothing else (Godot 4 shows nothing without). With
 * OpenGL ES the driver does the same itself, as ES 3.0 requires the format.
 *
 * The card gets an image of an ordinary format of the same size (RGBA8, R16, R16G16); the texels are decoded when
 * vkCmdCopyBufferToImage() is recorded, from the memory the app wrote them to, into a buffer of ours, which lives until
 * the command buffer is reset. Known limits: an app that fills the buffer only after recording the copy gets the
 * old contents, and one that fills it with the graphics card gets nothing if its memory isn't visible to the CPU.
 */

#include <stdio.h>
#include <string.h>

#include <vulkan/vulkan.h>

#include <glib.h>

#include "etc2_decode.h"
#include "vulkan_etc2.h"

#define CHUNK_SIZE (4 * 1024 * 1024)

struct memory {
	VkDevice device;
	VkDeviceSize size;
	gboolean host_visible;
	uint8_t *map; /* address of offset 0 while the app has it mapped */
};

struct buffer {
	VkDeviceMemory memory;
	VkDeviceSize offset;
};

struct image {
	enum etc2_kind kind;
	uint32_t layers;
	VkExtent3D extent;
};

/* memory for decoded texels */
struct chunk {
	VkBuffer buffer;
	VkDeviceMemory memory;
	uint8_t *map;
	VkDeviceSize size, used;
};

struct commands {
	VkDevice device;
	VkCommandPool pool;
	GArray *chunks;
};

static GMutex lock; /* for all of the following */
static GHashTable *devices;  /* VkDevice -> VkPhysicalDevice, those that need this */
static GHashTable *memories; /* VkDeviceMemory -> struct memory */
static GHashTable *buffers;  /* VkBuffer -> struct buffer */
static GHashTable *images;   /* VkImage -> struct image, those with an ETC2 format */
static GHashTable *command_buffers; /* VkCommandBuffer -> struct commands */

static gboolean format_kind(VkFormat format, enum etc2_kind *kind, VkFormat *replacement)
{
	switch (format) {
#define FORMAT(etc, k, host)               \
	case VK_FORMAT_##etc##_BLOCK:      \
		*kind = k;                 \
		*replacement = VK_FORMAT_##host; \
		return TRUE;
		FORMAT(ETC2_R8G8B8_UNORM, ETC2_RGB, R8G8B8A8_UNORM)
		FORMAT(ETC2_R8G8B8_SRGB, ETC2_RGB, R8G8B8A8_SRGB)
		FORMAT(ETC2_R8G8B8A1_UNORM, ETC2_RGBA1, R8G8B8A8_UNORM)
		FORMAT(ETC2_R8G8B8A1_SRGB, ETC2_RGBA1, R8G8B8A8_SRGB)
		FORMAT(ETC2_R8G8B8A8_UNORM, ETC2_RGBA8, R8G8B8A8_UNORM)
		FORMAT(ETC2_R8G8B8A8_SRGB, ETC2_RGBA8, R8G8B8A8_SRGB)
		FORMAT(EAC_R11_UNORM, EAC_R11, R16_UNORM)
		FORMAT(EAC_R11_SNORM, EAC_R11S, R16_SNORM)
		FORMAT(EAC_R11G11_UNORM, EAC_RG11, R16G16_UNORM)
		FORMAT(EAC_R11G11_SNORM, EAC_RG11S, R16G16_SNORM)
#undef FORMAT
		default:
			return FALSE;
	}
}

static VkFormat host_format(VkFormat format)
{
	enum etc2_kind kind;
	VkFormat replacement;
	return format_kind(format, &kind, &replacement) ? replacement : format;
}

/* whether a graphics card needs this; asked rarely (vkCreateDevice(), vkGetPhysicalDevice…()) */
static gboolean lacks_etc2(VkPhysicalDevice pdev)
{
	VkPhysicalDeviceFeatures features;
	vkGetPhysicalDeviceFeatures(pdev, &features);
	return !features.textureCompressionETC2;
}

static gboolean emulated(VkDevice device)
{
	g_mutex_lock(&lock);
	gboolean found = devices && g_hash_table_contains(devices, device);
	g_mutex_unlock(&lock);
	return found;
}

static const void *find_struct(const void *next, VkStructureType type)
{
	for (const VkBaseInStructure *s = next; s; s = s->pNext)
		if (s->sType == type)
			return s;
	return NULL;
}

/* --- what the graphics card can do --- */

static void etc2_vkGetPhysicalDeviceFeatures(VkPhysicalDevice pdev, VkPhysicalDeviceFeatures *features)
{
	vkGetPhysicalDeviceFeatures(pdev, features);
	features->textureCompressionETC2 = VK_TRUE;
}

static void etc2_vkGetPhysicalDeviceFeatures2(VkPhysicalDevice pdev, VkPhysicalDeviceFeatures2 *features)
{
	vkGetPhysicalDeviceFeatures2(pdev, features);
	features->features.textureCompressionETC2 = VK_TRUE;
}

/* a compressed texture can be read and copied, and nothing else */
#define TEXTURE_FEATURES (VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT | VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT | VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_TRANSFER_SRC_BIT | VK_FORMAT_FEATURE_TRANSFER_DST_BIT)

static void etc2_vkGetPhysicalDeviceFormatProperties(VkPhysicalDevice pdev, VkFormat format, VkFormatProperties *properties)
{
	VkFormat host = host_format(format);
	if (host == format || !lacks_etc2(pdev)) {
		vkGetPhysicalDeviceFormatProperties(pdev, format, properties);
		return;
	}
	vkGetPhysicalDeviceFormatProperties(pdev, host, properties);
	properties->linearTilingFeatures = 0;
	properties->optimalTilingFeatures &= TEXTURE_FEATURES;
	properties->bufferFeatures = 0;
}

static void etc2_vkGetPhysicalDeviceFormatProperties2(VkPhysicalDevice pdev, VkFormat format, VkFormatProperties2 *properties)
{
	VkFormat host = host_format(format);
	if (host == format || !lacks_etc2(pdev)) {
		vkGetPhysicalDeviceFormatProperties2(pdev, format, properties);
		return;
	}
	vkGetPhysicalDeviceFormatProperties2(pdev, host, properties);
	properties->formatProperties.linearTilingFeatures = 0;
	properties->formatProperties.optimalTilingFeatures &= TEXTURE_FEATURES;
	properties->formatProperties.bufferFeatures = 0;
	VkFormatProperties3 *properties3 = (VkFormatProperties3 *)find_struct(properties->pNext, VK_STRUCTURE_TYPE_FORMAT_PROPERTIES_3);
	if (properties3) { // its bits have the same values
		properties3->linearTilingFeatures = 0;
		properties3->optimalTilingFeatures &= TEXTURE_FEATURES;
		properties3->bufferFeatures = 0;
	}
}

#define TEXTURE_USAGE (VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT)
/* these need a compressed format */
#define BLOCK_FLAGS VK_IMAGE_CREATE_BLOCK_TEXEL_VIEW_COMPATIBLE_BIT

static VkResult etc2_vkGetPhysicalDeviceImageFormatProperties(VkPhysicalDevice pdev, VkFormat format, VkImageType type, VkImageTiling tiling, VkImageUsageFlags usage, VkImageCreateFlags flags, VkImageFormatProperties *properties)
{
	VkFormat host = host_format(format);
	if (host != format && lacks_etc2(pdev)) {
		if (tiling != VK_IMAGE_TILING_OPTIMAL || (usage & ~TEXTURE_USAGE)) {
			memset(properties, 0, sizeof(*properties));
			return VK_ERROR_FORMAT_NOT_SUPPORTED;
		}
		format = host;
		flags &= ~BLOCK_FLAGS;
	}
	return vkGetPhysicalDeviceImageFormatProperties(pdev, format, type, tiling, usage, flags, properties);
}

/* the formats of an image's views, while the host reads them */
struct format_list {
	VkImageFormatListCreateInfo *info;
	const VkFormat *original;
	VkFormat *replaced;
};

static void replace_format_list(const void *next, struct format_list *list)
{
	list->info = (VkImageFormatListCreateInfo *)find_struct(next, VK_STRUCTURE_TYPE_IMAGE_FORMAT_LIST_CREATE_INFO);
	if (!list->info)
		return;
	list->original = list->info->pViewFormats;
	list->replaced = g_new(VkFormat, list->info->viewFormatCount + 1);
	for (uint32_t i = 0; i < list->info->viewFormatCount; i++)
		list->replaced[i] = host_format(list->original[i]);
	list->info->pViewFormats = list->replaced;
}

static void restore_format_list(struct format_list *list)
{
	if (!list->info)
		return;
	list->info->pViewFormats = list->original;
	g_free(list->replaced);
}

static VkResult etc2_vkGetPhysicalDeviceImageFormatProperties2(VkPhysicalDevice pdev, const VkPhysicalDeviceImageFormatInfo2 *info, VkImageFormatProperties2 *properties)
{
	VkFormat host = host_format(info->format);
	if (host == info->format || !lacks_etc2(pdev))
		return vkGetPhysicalDeviceImageFormatProperties2(pdev, info, properties);
	if (info->tiling != VK_IMAGE_TILING_OPTIMAL || (info->usage & ~TEXTURE_USAGE)) {
		memset(&properties->imageFormatProperties, 0, sizeof(properties->imageFormatProperties));
		return VK_ERROR_FORMAT_NOT_SUPPORTED;
	}
	VkPhysicalDeviceImageFormatInfo2 host_info = *info;
	struct format_list list;
	host_info.format = host;
	host_info.flags &= ~BLOCK_FLAGS;
	replace_format_list(info->pNext, &list);
	VkResult ret = vkGetPhysicalDeviceImageFormatProperties2(pdev, &host_info, properties);
	restore_format_list(&list);
	return ret;
}

/* --- devices --- */

void etc2_prepare_device(VkPhysicalDevice pdev, VkDeviceCreateInfo *info, struct etc2_device_info *saved)
{
	saved->feature = NULL;
	if (!lacks_etc2(pdev))
		return;
	if (info->pEnabledFeatures) {
		saved->features = *info->pEnabledFeatures;
		saved->features.textureCompressionETC2 = VK_FALSE;
		info->pEnabledFeatures = &saved->features;
	}
	VkPhysicalDeviceFeatures2 *features2 = (VkPhysicalDeviceFeatures2 *)find_struct(info->pNext, VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2);
	if (features2 && features2->features.textureCompressionETC2) {
		saved->feature = &features2->features.textureCompressionETC2;
		*saved->feature = VK_FALSE;
	}
}

static void free_commands(gpointer data)
{
	struct commands *commands = data;
	g_array_free(commands->chunks, TRUE);
	g_free(commands);
}

void etc2_device_created(VkPhysicalDevice pdev, const struct etc2_device_info *saved, VkResult result, VkDevice device)
{
	if (saved->feature)
		*saved->feature = VK_TRUE;
	if (result != VK_SUCCESS || !lacks_etc2(pdev))
		return;
	g_mutex_lock(&lock);
	if (!devices) {
		devices = g_hash_table_new(NULL, NULL);
		memories = g_hash_table_new_full(NULL, NULL, NULL, g_free);
		buffers = g_hash_table_new_full(NULL, NULL, NULL, g_free);
		images = g_hash_table_new_full(NULL, NULL, NULL, g_free);
		command_buffers = g_hash_table_new_full(NULL, NULL, NULL, free_commands);
	}
	g_hash_table_insert(devices, device, pdev);
	g_mutex_unlock(&lock);
}

/* `lock` is held; the command buffer isn't in use any more */
static void release_chunks(struct commands *commands)
{
	for (guint i = 0; i < commands->chunks->len; i++) {
		struct chunk *chunk = &g_array_index(commands->chunks, struct chunk, i);
		vkDestroyBuffer(commands->device, chunk->buffer, NULL);
		vkFreeMemory(commands->device, chunk->memory, NULL);
	}
	g_array_set_size(commands->chunks, 0);
}

/* all command buffers of a pool, or of a device with VK_NULL_HANDLE */
static void release_pool(VkDevice device, VkCommandPool pool, gboolean forget)
{
	GHashTableIter iter;
	gpointer value;
	g_mutex_lock(&lock);
	if (command_buffers) {
		g_hash_table_iter_init(&iter, command_buffers);
		while (g_hash_table_iter_next(&iter, NULL, &value)) {
			struct commands *commands = value;
			if (commands->device != device || (pool && commands->pool != pool))
				continue;
			release_chunks(commands);
			if (forget)
				g_hash_table_iter_remove(&iter);
		}
	}
	g_mutex_unlock(&lock);
}

/* before the host's vkDestroyDevice() */
void etc2_device_destroyed(VkDevice device)
{
	if (!emulated(device))
		return;
	release_pool(device, VK_NULL_HANDLE, TRUE);
	g_mutex_lock(&lock);
	g_hash_table_remove(devices, device);
	g_mutex_unlock(&lock);
}

/* --- where the app's texels are --- */

static VkResult etc2_vkAllocateMemory(VkDevice device, const VkMemoryAllocateInfo *info, const VkAllocationCallbacks *allocator, VkDeviceMemory *memory)
{
	VkResult ret = vkAllocateMemory(device, info, allocator, memory);
	if (ret != VK_SUCCESS || !emulated(device))
		return ret;
	VkPhysicalDeviceMemoryProperties properties;
	struct memory *entry = g_new0(struct memory, 1);
	entry->device = device;
	entry->size = info->allocationSize;
	g_mutex_lock(&lock);
	vkGetPhysicalDeviceMemoryProperties(g_hash_table_lookup(devices, device), &properties);
	entry->host_visible = properties.memoryTypes[info->memoryTypeIndex].propertyFlags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT;
	g_hash_table_replace(memories, *memory, entry);
	g_mutex_unlock(&lock);
	return ret;
}

static void etc2_vkFreeMemory(VkDevice device, VkDeviceMemory memory, const VkAllocationCallbacks *allocator)
{
	g_mutex_lock(&lock);
	if (memories && memory)
		g_hash_table_remove(memories, memory);
	g_mutex_unlock(&lock);
	vkFreeMemory(device, memory, allocator);
}

/* under the lock: the decoder may be mapping the same memory in another thread */
static VkResult etc2_vkMapMemory(VkDevice device, VkDeviceMemory memory, VkDeviceSize offset, VkDeviceSize size, VkMemoryMapFlags flags, void **data)
{
	g_mutex_lock(&lock);
	VkResult ret = vkMapMemory(device, memory, offset, size, flags, data);
	struct memory *entry = memories ? g_hash_table_lookup(memories, memory) : NULL;
	if (ret == VK_SUCCESS && entry)
		entry->map = (uint8_t *)*data - offset;
	g_mutex_unlock(&lock);
	return ret;
}

static void etc2_vkUnmapMemory(VkDevice device, VkDeviceMemory memory)
{
	g_mutex_lock(&lock);
	struct memory *entry = memories ? g_hash_table_lookup(memories, memory) : NULL;
	if (entry)
		entry->map = NULL;
	vkUnmapMemory(device, memory);
	g_mutex_unlock(&lock);
}

static VkResult etc2_vkMapMemory2KHR(VkDevice device, const VkMemoryMapInfoKHR *info, void **data)
{
	return etc2_vkMapMemory(device, info->memory, info->offset, info->size, info->flags, data);
}

static VkResult etc2_vkUnmapMemory2KHR(VkDevice device, const VkMemoryUnmapInfoKHR *info)
{
	etc2_vkUnmapMemory(device, info->memory);
	return VK_SUCCESS;
}

static VkResult etc2_vkBindBufferMemory(VkDevice device, VkBuffer buffer, VkDeviceMemory memory, VkDeviceSize offset)
{
	VkResult ret = vkBindBufferMemory(device, buffer, memory, offset);
	g_mutex_lock(&lock);
	if (ret == VK_SUCCESS && buffers) {
		struct buffer *entry = g_new(struct buffer, 1);
		entry->memory = memory;
		entry->offset = offset;
		g_hash_table_replace(buffers, buffer, entry);
	}
	g_mutex_unlock(&lock);
	return ret;
}

static VkResult etc2_vkBindBufferMemory2(VkDevice device, uint32_t count, const VkBindBufferMemoryInfo *infos)
{
	VkResult ret = VK_SUCCESS;
	for (uint32_t i = 0; i < count; i++) {
		VkResult result = etc2_vkBindBufferMemory(device, infos[i].buffer, infos[i].memory, infos[i].memoryOffset);
		if (result != VK_SUCCESS)
			ret = result;
	}
	return ret;
}

static void etc2_vkDestroyBuffer(VkDevice device, VkBuffer buffer, const VkAllocationCallbacks *allocator)
{
	g_mutex_lock(&lock);
	if (buffers && buffer)
		g_hash_table_remove(buffers, buffer);
	g_mutex_unlock(&lock);
	vkDestroyBuffer(device, buffer, allocator);
}

/* --- images --- */

static VkResult etc2_vkCreateImage(VkDevice device, const VkImageCreateInfo *info, const VkAllocationCallbacks *allocator, VkImage *image)
{
	enum etc2_kind kind;
	VkFormat host;
	if (!format_kind(info->format, &kind, &host) || !emulated(device))
		return vkCreateImage(device, info, allocator, image);
	VkImageCreateInfo host_info = *info;
	struct format_list list;
	host_info.format = host;
	host_info.flags &= ~BLOCK_FLAGS;
	replace_format_list(info->pNext, &list);
	VkResult ret = vkCreateImage(device, &host_info, allocator, image);
	restore_format_list(&list);
	if (ret == VK_SUCCESS) {
		struct image *entry = g_new(struct image, 1);
		entry->kind = kind;
		entry->layers = info->arrayLayers;
		entry->extent = info->extent;
		g_mutex_lock(&lock);
		g_hash_table_replace(images, *image, entry);
		g_mutex_unlock(&lock);
	}
	return ret;
}

static void etc2_vkDestroyImage(VkDevice device, VkImage image, const VkAllocationCallbacks *allocator)
{
	g_mutex_lock(&lock);
	if (images && image)
		g_hash_table_remove(images, image);
	g_mutex_unlock(&lock);
	vkDestroyImage(device, image, allocator);
}

static VkResult etc2_vkCreateImageView(VkDevice device, const VkImageViewCreateInfo *info, const VkAllocationCallbacks *allocator, VkImageView *view)
{
	VkFormat host = host_format(info->format);
	if (host == info->format || !emulated(device))
		return vkCreateImageView(device, info, allocator, view);
	VkImageViewCreateInfo host_info = *info;
	host_info.format = host;
	return vkCreateImageView(device, &host_info, allocator, view);
}

static void etc2_vkGetDeviceImageMemoryRequirements(VkDevice device, const VkDeviceImageMemoryRequirements *info, VkMemoryRequirements2 *requirements)
{
	PFN_vkGetDeviceImageMemoryRequirements host_function = (PFN_vkGetDeviceImageMemoryRequirements)vkGetDeviceProcAddr(device, "vkGetDeviceImageMemoryRequirements");
	if (!host_function)
		host_function = (PFN_vkGetDeviceImageMemoryRequirements)vkGetDeviceProcAddr(device, "vkGetDeviceImageMemoryRequirementsKHR");
	VkFormat host = host_format(info->pCreateInfo->format);
	if (host == info->pCreateInfo->format || !emulated(device)) {
		host_function(device, info, requirements);
		return;
	}
	VkDeviceImageMemoryRequirements host_info = *info;
	VkImageCreateInfo image_info = *info->pCreateInfo;
	struct format_list list;
	image_info.format = host;
	image_info.flags &= ~BLOCK_FLAGS;
	host_info.pCreateInfo = &image_info;
	replace_format_list(image_info.pNext, &list);
	host_function(device, &host_info, requirements);
	restore_format_list(&list);
}

/* --- command buffers --- */

static VkResult etc2_vkAllocateCommandBuffers(VkDevice device, const VkCommandBufferAllocateInfo *info, VkCommandBuffer *out)
{
	VkResult ret = vkAllocateCommandBuffers(device, info, out);
	if (ret != VK_SUCCESS || !emulated(device))
		return ret;
	g_mutex_lock(&lock);
	for (uint32_t i = 0; i < info->commandBufferCount; i++) {
		struct commands *commands = g_new(struct commands, 1);
		commands->device = device;
		commands->pool = info->commandPool;
		commands->chunks = g_array_new(FALSE, TRUE, sizeof(struct chunk));
		g_hash_table_replace(command_buffers, out[i], commands);
	}
	g_mutex_unlock(&lock);
	return ret;
}

static void release_command_buffer(VkCommandBuffer command_buffer, gboolean forget)
{
	g_mutex_lock(&lock);
	struct commands *commands = command_buffers && command_buffer ? g_hash_table_lookup(command_buffers, command_buffer) : NULL;
	if (commands) {
		release_chunks(commands);
		if (forget)
			g_hash_table_remove(command_buffers, command_buffer);
	}
	g_mutex_unlock(&lock);
}

static void etc2_vkFreeCommandBuffers(VkDevice device, VkCommandPool pool, uint32_t count, const VkCommandBuffer *freed)
{
	for (uint32_t i = 0; i < count; i++)
		release_command_buffer(freed[i], TRUE);
	vkFreeCommandBuffers(device, pool, count, freed);
}

/* the buffers go after the reset: until then the command buffer names them */
static VkResult etc2_vkResetCommandBuffer(VkCommandBuffer command_buffer, VkCommandBufferResetFlags flags)
{
	VkResult ret = vkResetCommandBuffer(command_buffer, flags);
	release_command_buffer(command_buffer, FALSE);
	return ret;
}

static VkResult etc2_vkBeginCommandBuffer(VkCommandBuffer command_buffer, const VkCommandBufferBeginInfo *info)
{
	VkResult ret = vkBeginCommandBuffer(command_buffer, info); // resets it
	release_command_buffer(command_buffer, FALSE);
	return ret;
}

static VkResult etc2_vkResetCommandPool(VkDevice device, VkCommandPool pool, VkCommandPoolResetFlags flags)
{
	VkResult ret = vkResetCommandPool(device, pool, flags);
	release_pool(device, pool, FALSE);
	return ret;
}

static void etc2_vkDestroyCommandPool(VkDevice device, VkCommandPool pool, const VkAllocationCallbacks *allocator)
{
	vkDestroyCommandPool(device, pool, allocator);
	if (pool)
		release_pool(device, pool, TRUE);
}

/* `lock` is held */
static gboolean new_chunk(struct commands *commands, VkDeviceSize size, struct chunk *chunk)
{
	VkDevice device = commands->device;
	VkPhysicalDeviceMemoryProperties properties;
	VkMemoryRequirements requirements;
	VkBufferCreateInfo buffer_info = {.sType = VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size = size, .usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT};
	memset(chunk, 0, sizeof(*chunk));
	chunk->size = size;
	if (vkCreateBuffer(device, &buffer_info, NULL, &chunk->buffer) != VK_SUCCESS)
		return FALSE;
	vkGetBufferMemoryRequirements(device, chunk->buffer, &requirements);
	vkGetPhysicalDeviceMemoryProperties(g_hash_table_lookup(devices, device), &properties);
	/* AOSP and the specification: there is always a type with both, for every buffer */
	VkMemoryPropertyFlags wanted = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
	for (uint32_t i = 0; i < properties.memoryTypeCount; i++) {
		if (!(requirements.memoryTypeBits & (1u << i)) || (properties.memoryTypes[i].propertyFlags & wanted) != wanted)
			continue;
		VkMemoryAllocateInfo memory_info = {.sType = VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO, .allocationSize = requirements.size, .memoryTypeIndex = i};
		if (vkAllocateMemory(device, &memory_info, NULL, &chunk->memory) != VK_SUCCESS)
			continue;
		if (vkBindBufferMemory(device, chunk->buffer, chunk->memory, 0) == VK_SUCCESS
		    && vkMapMemory(device, chunk->memory, 0, VK_WHOLE_SIZE, 0, (void **)&chunk->map) == VK_SUCCESS)
			return TRUE;
		break;
	}
	vkDestroyBuffer(device, chunk->buffer, NULL);
	vkFreeMemory(device, chunk->memory, NULL);
	return FALSE;
}

static struct chunk *get_space(struct commands *commands, VkDeviceSize size)
{
	GArray *chunks = commands->chunks;
	if (chunks->len) {
		struct chunk *last = &g_array_index(chunks, struct chunk, chunks->len - 1);
		if (last->size - last->used >= size)
			return last;
	}
	struct chunk chunk;
	if (!new_chunk(commands, MAX(size, CHUNK_SIZE), &chunk))
		return NULL;
	g_array_append_val(chunks, chunk);
	return &g_array_index(chunks, struct chunk, chunks->len - 1);
}

/* `lock` is held; decodes a region into a buffer of ours and records its copy */
static gboolean copy_region(VkCommandBuffer command_buffer, struct commands *commands, const struct image *image, const uint8_t *src, VkDeviceSize available, VkImage dst, VkImageLayout layout, const VkBufferImageCopy *region)
{
	VkBufferImageCopy copy = *region;
	/* a compressed picture's extent may be given in whole blocks where the mip level ends within one */
	uint32_t level = region->imageSubresource.mipLevel;
	uint32_t level_width = MAX(image->extent.width >> level, 1), level_height = MAX(image->extent.height >> level, 1);
	if (region->imageOffset.x >= level_width || region->imageOffset.y >= level_height)
		return FALSE;
	uint32_t width = MIN(region->imageExtent.width, level_width - region->imageOffset.x);
	uint32_t height = MIN(region->imageExtent.height, level_height - region->imageOffset.y);
	if (copy.imageSubresource.layerCount == VK_REMAINING_ARRAY_LAYERS)
		copy.imageSubresource.layerCount = image->layers - copy.imageSubresource.baseArrayLayer;
	uint32_t slices = region->imageExtent.depth * copy.imageSubresource.layerCount;
	if (!width || !height || !slices)
		return TRUE;

	size_t src_stride = (size_t)(((region->bufferRowLength ? region->bufferRowLength : region->imageExtent.width) + 3) / 4) * etc2_block_size(image->kind);
	size_t src_slice = src_stride * (((region->bufferImageHeight ? region->bufferImageHeight : region->imageExtent.height) + 3) / 4);
	size_t src_size = src_slice * (slices - 1) + src_stride * ((height + 3) / 4 - 1) + (size_t)((width + 3) / 4) * etc2_block_size(image->kind);
	if (region->bufferOffset > available || src_size > available - region->bufferOffset)
		return FALSE;
	src += region->bufferOffset;

	size_t dst_stride = (size_t)width * etc2_texel_size(image->kind), dst_slice = dst_stride * height;
	VkDeviceSize size = (dst_slice * slices + 15) & ~(VkDeviceSize)15;
	struct chunk *chunk = get_space(commands, size);
	if (!chunk)
		return FALSE;
	for (uint32_t i = 0; i < slices; i++)
		etc2_decode(image->kind, src + i * src_slice, src_stride, chunk->map + chunk->used + i * dst_slice, dst_stride, width, height);
	copy.bufferOffset = chunk->used;
	copy.bufferRowLength = copy.bufferImageHeight = 0;
	copy.imageExtent.width = width;
	copy.imageExtent.height = height;
	chunk->used += size;
	vkCmdCopyBufferToImage(command_buffer, chunk->buffer, dst, layout, 1, &copy);
	return TRUE;
}

static void etc2_vkCmdCopyBufferToImage(VkCommandBuffer command_buffer, VkBuffer src, VkImage dst, VkImageLayout layout, uint32_t count, const VkBufferImageCopy *regions)
{
	g_mutex_lock(&lock);
	const struct image *image = images ? g_hash_table_lookup(images, dst) : NULL;
	struct commands *commands = image ? g_hash_table_lookup(command_buffers, command_buffer) : NULL;
	if (!commands) {
		g_mutex_unlock(&lock);
		vkCmdCopyBufferToImage(command_buffer, src, dst, layout, count, regions);
		return;
	}
	const struct buffer *buffer = g_hash_table_lookup(buffers, src);
	struct memory *memory = buffer ? g_hash_table_lookup(memories, buffer->memory) : NULL;
	uint8_t *map = memory ? memory->map : NULL;
	if (memory && !map && memory->host_visible && vkMapMemory(memory->device, buffer->memory, 0, VK_WHOLE_SIZE, 0, (void **)&map) != VK_SUCCESS)
		map = NULL;
	gboolean ok = map != NULL;
	for (uint32_t i = 0; i < count && map; i++)
		ok &= copy_region(command_buffer, commands, image, map + buffer->offset, memory->size - buffer->offset, dst, layout, &regions[i]);
	if (map && !memory->map)
		vkUnmapMemory(memory->device, buffer->memory);
	g_mutex_unlock(&lock);
	static gsize warned;
	if (!ok && g_once_init_enter(&warned)) {
		fprintf(stderr, "vkCmdCopyBufferToImage: an ETC2 texture could not be decoded\n");
		g_once_init_leave(&warned, 1);
	}
}

static void etc2_vkCmdCopyBufferToImage2(VkCommandBuffer command_buffer, const VkCopyBufferToImageInfo2 *info)
{
	VkBufferImageCopy *regions = g_new(VkBufferImageCopy, info->regionCount);
	for (uint32_t i = 0; i < info->regionCount; i++) {
		const VkBufferImageCopy2 *region = &info->pRegions[i];
		regions[i] = (VkBufferImageCopy){region->bufferOffset, region->bufferRowLength, region->bufferImageHeight, region->imageSubresource, region->imageOffset, region->imageExtent};
	}
	etc2_vkCmdCopyBufferToImage(command_buffer, info->srcBuffer, info->dstImage, info->dstImageLayout, info->regionCount, regions);
	g_free(regions);
}

/* --- names --- */

#define PROC2(name_, fn)           \
	if (!strcmp(name, #name_)) \
		return (PFN_vkVoidFunction)etc2_##fn;
#define PROC(fn) PROC2(fn, fn)

static PFN_vkVoidFunction device_proc(const char *name)
{
	PROC(vkAllocateMemory)
	PROC(vkFreeMemory)
	PROC(vkMapMemory)
	PROC(vkUnmapMemory)
	PROC(vkMapMemory2KHR)
	PROC(vkUnmapMemory2KHR)
	PROC2(vkMapMemory2, vkMapMemory2KHR)
	PROC2(vkUnmapMemory2, vkUnmapMemory2KHR)
	PROC(vkBindBufferMemory)
	PROC(vkBindBufferMemory2)
	PROC2(vkBindBufferMemory2KHR, vkBindBufferMemory2)
	PROC(vkDestroyBuffer)
	PROC(vkCreateImage)
	PROC(vkDestroyImage)
	PROC(vkCreateImageView)
	PROC(vkGetDeviceImageMemoryRequirements)
	PROC2(vkGetDeviceImageMemoryRequirementsKHR, vkGetDeviceImageMemoryRequirements)
	PROC(vkAllocateCommandBuffers)
	PROC(vkFreeCommandBuffers)
	PROC(vkResetCommandBuffer)
	PROC(vkBeginCommandBuffer)
	PROC(vkResetCommandPool)
	PROC(vkDestroyCommandPool)
	PROC(vkCmdCopyBufferToImage)
	PROC(vkCmdCopyBufferToImage2)
	PROC2(vkCmdCopyBufferToImage2KHR, vkCmdCopyBufferToImage2)
	return NULL;
}

PFN_vkVoidFunction etc2_device_proc(VkDevice device, const char *name)
{
	return emulated(device) ? device_proc(name) : NULL;
}

PFN_vkVoidFunction etc2_instance_proc(const char *name)
{
	PROC(vkGetPhysicalDeviceFeatures)
	PROC(vkGetPhysicalDeviceFeatures2)
	PROC2(vkGetPhysicalDeviceFeatures2KHR, vkGetPhysicalDeviceFeatures2)
	PROC(vkGetPhysicalDeviceFormatProperties)
	PROC(vkGetPhysicalDeviceFormatProperties2)
	PROC2(vkGetPhysicalDeviceFormatProperties2KHR, vkGetPhysicalDeviceFormatProperties2)
	PROC(vkGetPhysicalDeviceImageFormatProperties)
	PROC(vkGetPhysicalDeviceImageFormatProperties2)
	PROC2(vkGetPhysicalDeviceImageFormatProperties2KHR, vkGetPhysicalDeviceImageFormatProperties2)
	return device_proc(name);
}

/* the same for apps linking libvulkan.so directly */
#define EXPORT(ret, fn, params, args) \
	ret bionic_##fn params { return etc2_##fn args; }
EXPORT(void, vkGetPhysicalDeviceFeatures, (VkPhysicalDevice p, VkPhysicalDeviceFeatures *f), (p, f))
EXPORT(void, vkGetPhysicalDeviceFeatures2, (VkPhysicalDevice p, VkPhysicalDeviceFeatures2 *f), (p, f))
EXPORT(void, vkGetPhysicalDeviceFormatProperties, (VkPhysicalDevice p, VkFormat f, VkFormatProperties *o), (p, f, o))
EXPORT(void, vkGetPhysicalDeviceFormatProperties2, (VkPhysicalDevice p, VkFormat f, VkFormatProperties2 *o), (p, f, o))
EXPORT(VkResult, vkGetPhysicalDeviceImageFormatProperties, (VkPhysicalDevice p, VkFormat f, VkImageType y, VkImageTiling t, VkImageUsageFlags u, VkImageCreateFlags c, VkImageFormatProperties *o), (p, f, y, t, u, c, o))
EXPORT(VkResult, vkGetPhysicalDeviceImageFormatProperties2, (VkPhysicalDevice p, const VkPhysicalDeviceImageFormatInfo2 *i, VkImageFormatProperties2 *o), (p, i, o))
EXPORT(VkResult, vkAllocateMemory, (VkDevice d, const VkMemoryAllocateInfo *i, const VkAllocationCallbacks *a, VkDeviceMemory *m), (d, i, a, m))
EXPORT(void, vkFreeMemory, (VkDevice d, VkDeviceMemory m, const VkAllocationCallbacks *a), (d, m, a))
EXPORT(VkResult, vkMapMemory, (VkDevice d, VkDeviceMemory m, VkDeviceSize o, VkDeviceSize s, VkMemoryMapFlags f, void **p), (d, m, o, s, f, p))
EXPORT(void, vkUnmapMemory, (VkDevice d, VkDeviceMemory m), (d, m))
EXPORT(VkResult, vkBindBufferMemory, (VkDevice d, VkBuffer b, VkDeviceMemory m, VkDeviceSize o), (d, b, m, o))
EXPORT(VkResult, vkBindBufferMemory2, (VkDevice d, uint32_t n, const VkBindBufferMemoryInfo *i), (d, n, i))
EXPORT(void, vkDestroyBuffer, (VkDevice d, VkBuffer b, const VkAllocationCallbacks *a), (d, b, a))
EXPORT(VkResult, vkCreateImage, (VkDevice d, const VkImageCreateInfo *i, const VkAllocationCallbacks *a, VkImage *o), (d, i, a, o))
EXPORT(void, vkDestroyImage, (VkDevice d, VkImage i, const VkAllocationCallbacks *a), (d, i, a))
EXPORT(VkResult, vkCreateImageView, (VkDevice d, const VkImageViewCreateInfo *i, const VkAllocationCallbacks *a, VkImageView *v), (d, i, a, v))
EXPORT(VkResult, vkAllocateCommandBuffers, (VkDevice d, const VkCommandBufferAllocateInfo *i, VkCommandBuffer *c), (d, i, c))
EXPORT(void, vkFreeCommandBuffers, (VkDevice d, VkCommandPool p, uint32_t n, const VkCommandBuffer *c), (d, p, n, c))
EXPORT(VkResult, vkResetCommandBuffer, (VkCommandBuffer c, VkCommandBufferResetFlags f), (c, f))
EXPORT(VkResult, vkBeginCommandBuffer, (VkCommandBuffer c, const VkCommandBufferBeginInfo *i), (c, i))
EXPORT(VkResult, vkResetCommandPool, (VkDevice d, VkCommandPool p, VkCommandPoolResetFlags f), (d, p, f))
EXPORT(void, vkDestroyCommandPool, (VkDevice d, VkCommandPool p, const VkAllocationCallbacks *a), (d, p, a))
EXPORT(void, vkCmdCopyBufferToImage, (VkCommandBuffer c, VkBuffer b, VkImage i, VkImageLayout l, uint32_t n, const VkBufferImageCopy *r), (c, b, i, l, n, r))
