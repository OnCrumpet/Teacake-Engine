/*
 * /dev/socket/logdw, where Android's liblog hands messages to the log daemon. Libraries in Rust write there themselves,
 * and some end the app when they cannot connect (DashPay Wallet). There is no daemon here: this process reads the
 * messages itself and passes them on to its liblog.
 */
#include <dlfcn.h>
#include <errno.h>
#include <pthread.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define LOGDW "/dev/socket/logdw"
#define HEADER 11 /* android_log_header_t: the buffer (1 byte), the thread (2), the time (4 + 4) */
#define LOG_ID_EVENTS 2
#define MAX_MESSAGE 4068 /* LOGGER_ENTRY_MAX_PAYLOAD */

static struct sockaddr_un own_address;
static socklen_t own_address_size; /* 0: there is no socket */

/* the priority (1 byte), the tag and the text, both with a 0 at the end */
static void *read_messages(void *data)
{
	int fd = (int)(intptr_t)data;
	int (*write_log)(int, const char *, const char *) = dlsym(RTLD_DEFAULT, "__android_log_write");
	char message[HEADER + MAX_MESSAGE + 2];
	ssize_t size;

	while ((size = recv(fd, message, sizeof(message) - 2, 0)) >= 0 || errno == EINTR) {
		if (size <= HEADER + 1 || !write_log || message[0] == LOG_ID_EVENTS)
			continue;
		message[size] = message[size + 1] = '\0';
		const char *tag = message + HEADER + 1;
		write_log(message[HEADER], tag, tag + strlen(tag) + 1);
	}
	close(fd);
	return NULL;
}

static void open_socket(void)
{
	/* with nothing but its family, the kernel gives the socket an unused abstract name */
	struct sockaddr_un address = {.sun_family = AF_UNIX};
	socklen_t size = sizeof(address);
	pthread_t thread;
	int fd = socket(AF_UNIX, SOCK_DGRAM | SOCK_CLOEXEC, 0);

	if (fd < 0)
		return;
	if (bind(fd, (struct sockaddr *)&address, sizeof(sa_family_t)) || getsockname(fd, (struct sockaddr *)&address, &size)
	    || pthread_create(&thread, NULL, read_messages, (void *)(intptr_t)fd)) {
		close(fd);
		return;
	}
	pthread_detach(thread);
	own_address = address;
	own_address_size = size;
}

int bionic_connect(int fd, const struct sockaddr *address, socklen_t size)
{
	static pthread_once_t once = PTHREAD_ONCE_INIT;
	const struct sockaddr_un *un = (const struct sockaddr_un *)address;
	size_t path = offsetof(struct sockaddr_un, sun_path);

	if (un && size >= path + strlen(LOGDW) && un->sun_family == AF_UNIX && !strncmp(un->sun_path, LOGDW, size - path)) {
		pthread_once(&once, open_socket);
		if (own_address_size)
			return connect(fd, (struct sockaddr *)&own_address, own_address_size);
	}
	return connect(fd, address, size);
}
