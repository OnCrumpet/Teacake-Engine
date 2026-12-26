/* What identifies the computer or its place, and what Android keeps from apps. */
#define _GNU_SOURCE
#include <errno.h>
#include <ifaddrs.h>
#include <netpacket/packet.h>
#include <string.h>
#include <sys/utsname.h>
#include <unistd.h>

/* phones have no name */
#define NAME "localhost"

int bionic_uname(struct utsname *buffer)
{
	int ret = uname(buffer);
	if (!ret)
		strcpy(buffer->nodename, NAME);
	return ret;
}

int bionic_gethostname(char *buffer, size_t size)
{
	if (size < sizeof(NAME)) {
		errno = ENAMETOOLONG;
		return -1;
	}
	strcpy(buffer, NAME);
	return 0;
}

/* Since Android 11 without the hardware addresses of the network cards */
int bionic_getifaddrs(struct ifaddrs **list)
{
	int ret = getifaddrs(list);
	if (ret)
		return ret;
	for (struct ifaddrs *i = *list; i; i = i->ifa_next) {
		if (!i->ifa_addr || i->ifa_addr->sa_family != AF_PACKET)
			continue;
		struct sockaddr_ll *address = (struct sockaddr_ll *)i->ifa_addr;
		memset(address->sll_addr, 0, sizeof(address->sll_addr));
	}
	return 0;
}
