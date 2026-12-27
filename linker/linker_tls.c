#include <assert.h>
#include <errno.h>
#include <limits.h>
#include <pthread.h>
#include <signal.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>

#include "linker_tls.h"

/* TLS Module Descriptor */
typedef struct {
	void *template_base;
	size_t template_size;
	size_t size;
	int align;
} tls_module_desc_t;

/*
 * Global registry of the modules. Any thread reads it without a lock, also inside a signal handler, so an array that
 * became too small stays allocated; together these are smaller than the current one.
 */
static struct {
	_Atomic(tls_module_desc_t *) modules;
	_Atomic size_t count;
	size_t capacity;
	pthread_mutex_t lock;
} global_module_registry = {
	.lock = PTHREAD_MUTEX_INITIALIZER
};

/*
 * The modules' data of one thread. Like in bionic (bionic_allocator, ScopedSignalBlocker), it does not come from
 * malloc(): the first access may be made by a signal handler that interrupted malloc() in the same thread, which then
 * waited for its own lock forever.
 */
struct mapping {
	struct mapping *next;
	size_t size;
};

struct thread_modules {
	struct mapping mapping; // the first one also holds this struct
	struct mapping *mappings;
	char *free, *end;
	int destructor_calls;
	size_t count;
	void **table;
};

#define TLS_MAPPING_SIZE (16 * 1024) // only the pages in use take memory

static __thread struct thread_modules *thread_modules __attribute__((tls_model("initial-exec")));
static pthread_key_t thread_modules_key; // for its destructor

static struct mapping *new_mapping(size_t size)
{
	size = (size + 4095) & ~(size_t)4095;
	struct mapping *mapping = mmap(NULL, size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
	if (mapping == MAP_FAILED)
		return NULL;
	mapping->size = size;
	return mapping;
}

/* zeroed memory that lives as long as the thread */
static void *thread_alloc(struct thread_modules *thread, size_t size, size_t align)
{
	if (align < sizeof(void *))
		align = sizeof(void *);
	uintptr_t address = ((uintptr_t)thread->free + align - 1) & ~(uintptr_t)(align - 1);
	if (address <= (uintptr_t)thread->end && size <= (uintptr_t)thread->end - address) {
		thread->free = (char *)address + size;
		return (void *)address;
	}

	size_t needed = sizeof(struct mapping) + align + size;
	struct mapping *mapping = new_mapping(needed > TLS_MAPPING_SIZE ? needed : TLS_MAPPING_SIZE);
	if (!mapping)
		return NULL;
	mapping->next = thread->mappings;
	thread->mappings = mapping;
	address = ((uintptr_t)(mapping + 1) + align - 1) & ~(uintptr_t)(align - 1);
	char *rest = (char *)address + size, *end = (char *)mapping + mapping->size;
	if (end - rest > thread->end - thread->free) {
		thread->free = rest;
		thread->end = end;
	}
	return (void *)address;
}

/* Destructors of other keys may still use the data, so it goes in the last round. */
static void free_thread_modules(void *ptr)
{
	struct thread_modules *thread = ptr;
	if (++thread->destructor_calls < PTHREAD_DESTRUCTOR_ITERATIONS) {
		pthread_setspecific(thread_modules_key, thread);
		return;
	}
	thread_modules = NULL;
	for (struct mapping *mapping = thread->mappings, *next; mapping; mapping = next) {
		next = mapping->next;
		munmap(mapping, mapping->size);
	}
}

/* early, as pthread_setspecific() calls malloc() for keys with high numbers */
static __attribute__((constructor)) void create_thread_modules_key(void)
{
	pthread_key_create(&thread_modules_key, free_thread_modules);
}

size_t __tls_register_module(void *template_base, size_t template_size, size_t size, int align)
{
	pthread_mutex_lock(&global_module_registry.lock);

	tls_module_desc_t *modules = global_module_registry.modules;
	size_t slot = global_module_registry.count;

	// grow registry if needed
	if (slot >= global_module_registry.capacity) {
		size_t new_capacity = global_module_registry.capacity == 0 ? 8 : global_module_registry.capacity * 2;
		tls_module_desc_t *new_modules = malloc(new_capacity * sizeof(tls_module_desc_t));

		if (!new_modules) {
			pthread_mutex_unlock(&global_module_registry.lock);
			return (size_t)-1;
		}

		if (slot)
			memcpy(new_modules, modules, slot * sizeof(tls_module_desc_t));
		modules = new_modules;
		global_module_registry.modules = new_modules;
		global_module_registry.capacity = new_capacity;
	}

	// add new module descriptor
	modules[slot] = (tls_module_desc_t){
	    .template_base = template_base,
	    .template_size = template_size,
	    .size = size,
	    .align = align,
	};
	global_module_registry.count = slot + 1; // after the descriptor, for readers without the lock

	pthread_mutex_unlock(&global_module_registry.lock);

	return slot;
}

/* the first access of this thread to the module; with all signals blocked */
static void *create_module_block(size_t slot)
{
	size_t count = global_module_registry.count;
	if (slot >= count)
		return NULL;

	struct thread_modules *thread = thread_modules;
	if (!thread) {
		thread = (struct thread_modules *)new_mapping(TLS_MAPPING_SIZE);
		if (!thread)
			return NULL;
		thread->mappings = &thread->mapping;
		thread->free = (char *)(thread + 1);
		thread->end = (char *)thread + thread->mapping.size;
		thread_modules = thread;
		pthread_setspecific(thread_modules_key, thread);
	}

	if (slot >= thread->count) {
		void **table = thread_alloc(thread, count * sizeof(void *), sizeof(void *));
		if (!table)
			return NULL;
		if (thread->count)
			memcpy(table, thread->table, thread->count * sizeof(void *));
		thread->table = table;
		thread->count = count;
	}

	if (!thread->table[slot]) { // a signal handler may have been faster
		tls_module_desc_t desc = global_module_registry.modules[slot];
		void *tls_block = thread_alloc(thread, desc.size, desc.align);
		if (!tls_block)
			return NULL;

		assert(desc.template_size <= (desc.template_base ? desc.size : 0));
		if (desc.template_size)
			memcpy(tls_block, desc.template_base, desc.template_size);

		// Store the allocated TLS block for this thread
		thread->table[slot] = tls_block;
	}

	return thread->table[slot];
}

/* look up TLS module for current thread */
void *__tls_get_module(size_t slot)
{
	struct thread_modules *thread = thread_modules;
	if (thread && slot < thread->count && thread->table[slot])
		return thread->table[slot];

	int saved_errno = errno;
	sigset_t all, old;
	sigfillset(&all);
	pthread_sigmask(SIG_BLOCK, &all, &old);
	void *block = create_module_block(slot);
	pthread_sigmask(SIG_SETMASK, &old, NULL);
	errno = saved_errno;
	return block;
}

/* this is called by the .so with the module_id (== slot) that we've put in during relocation */
#if defined(__i386__)
/* 32 bit x86 uses a different symbol name and calling convention, because
 * GNU decided that passing the parameter in a register is preferable and didn't
 * want the name to conflict with the de-facto standard by Sun (which always uses
 * native calling convention)
 *
 * glibc technically provides both, but bionic only supports the GNU version */
#define bionic___tls_get_addr bionic____tls_get_addr

__attribute__((regparm(1)))
#endif
uintptr_t bionic___tls_get_addr(struct tls_index *idx)
{
	void *module_base = __tls_get_module(idx->module);
	if (!module_base)
		return 0;

	return (uintptr_t)module_base + idx->offset;
}
