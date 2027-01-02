#define _GNU_SOURCE

#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdbool.h>
#include <stddef.h>
#include <sys/select.h>

/* An app's process may lock itself up with setrlimit(RLIMIT_NOFILE, 0) (the sandbox of Tilde Friends). Linux then
 * refuses every poll() with more entries than the limit, and the main loops of GLib, which Android's epoll() would
 * serve, spin with a warning each time. select() knows no such limit. This one is found before libc's. */
static int poll_by_select(struct pollfd *fds, nfds_t nfds, const struct timespec *timeout, const sigset_t *mask)
{
	fd_set in, out, pri;
	FD_ZERO(&in);
	FD_ZERO(&out);
	FD_ZERO(&pri);
	int max = -1;
	for (nfds_t i = 0; i < nfds; i++) {
		int fd = fds[i].fd;
		fds[i].revents = 0;
		if (fd < 0)
			continue;
		if (fd >= FD_SETSIZE) {
			errno = EINVAL;
			return -1;
		}
		if (fds[i].events & (POLLIN | POLLRDNORM))
			FD_SET(fd, &in);
		if (fds[i].events & (POLLOUT | POLLWRNORM))
			FD_SET(fd, &out);
		if (fds[i].events & POLLPRI)
			FD_SET(fd, &pri);
		if (fd > max)
			max = fd;
	}
	bool closed = false;
	if (pselect(max + 1, &in, &out, &pri, timeout, mask) < 0) {
		if (errno != EBADF)
			return -1;
		closed = true;
		FD_ZERO(&in);
		FD_ZERO(&out);
		FD_ZERO(&pri);
	}
	int ready = 0;
	for (nfds_t i = 0; i < nfds; i++) {
		if (fds[i].fd < 0)
			continue;
		if (FD_ISSET(fds[i].fd, &in))
			fds[i].revents |= fds[i].events & (POLLIN | POLLRDNORM);
		if (FD_ISSET(fds[i].fd, &out))
			fds[i].revents |= fds[i].events & (POLLOUT | POLLWRNORM);
		if (FD_ISSET(fds[i].fd, &pri))
			fds[i].revents |= POLLPRI;
		if (closed && fcntl(fds[i].fd, F_GETFD) < 0)
			fds[i].revents = POLLNVAL;
		if (fds[i].revents)
			ready++;
	}
	return ready;
}

__attribute__((visibility("default"))) int ppoll(struct pollfd *fds, nfds_t nfds, const struct timespec *timeout, const sigset_t *mask)
{
	static typeof(ppoll) *libc_ppoll;
	if (!libc_ppoll)
		libc_ppoll = dlsym(RTLD_NEXT, "ppoll");
	int ret = libc_ppoll(fds, nfds, timeout, mask);
	return ret < 0 && errno == EINVAL && nfds > 0 ? poll_by_select(fds, nfds, timeout, mask) : ret;
}

__attribute__((visibility("default"))) int poll(struct pollfd *fds, nfds_t nfds, int timeout)
{
	struct timespec wait = {timeout / 1000, timeout % 1000 * 1000000l};
	return ppoll(fds, nfds, timeout < 0 ? NULL : &wait, NULL);
}
