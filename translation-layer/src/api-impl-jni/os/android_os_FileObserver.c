#include <errno.h>
#include <stdio.h>
#include <string.h>
#include <sys/inotify.h>
#include <unistd.h>

#include "../generated_headers/android_os_FileObserver.h"

JNIEXPORT jint JNICALL Java_android_os_FileObserver_native_1init(JNIEnv *env, jclass this)
{
	int fd = inotify_init1(IN_CLOEXEC);

	if (fd < 0)
		fprintf(stderr, "FileObserver: inotify_init1: %s\n", strerror(errno));
	return fd;
}

JNIEXPORT jint JNICALL Java_android_os_FileObserver_native_1addWatch(JNIEnv *env, jclass this, jint fd, jstring path, jint mask)
{
	const char *path_chars = (*env)->GetStringUTFChars(env, path, NULL);
	/* IN_MASK_ADD: another observer may watch the file for other events */
	int descriptor = inotify_add_watch(fd, path_chars, (mask & IN_ALL_EVENTS) | IN_MASK_ADD);

	(*env)->ReleaseStringUTFChars(env, path, path_chars);
	return descriptor;
}

JNIEXPORT void JNICALL Java_android_os_FileObserver_native_1removeWatch(JNIEnv *env, jclass this, jint fd, jint descriptor)
{
	inotify_rm_watch(fd, descriptor);
}

JNIEXPORT void JNICALL Java_android_os_FileObserver_native_1observe(JNIEnv *env, jclass this, jint fd)
{
	char buffer[4096] __attribute__((aligned(__alignof__(struct inotify_event))));
	jmethodID dispatch = (*env)->GetStaticMethodID(env, this, "dispatch", "(IILjava/lang/String;)V");

	for (;;) {
		ssize_t size = read(fd, buffer, sizeof(buffer));

		if (size <= 0) {
			if (size < 0 && errno == EINTR)
				continue;
			fprintf(stderr, "FileObserver: read: %s\n", strerror(errno));
			return;
		}
		for (char *at = buffer; at < buffer + size;) {
			struct inotify_event *event = (struct inotify_event *)at;
			jstring name = event->len ? (*env)->NewStringUTF(env, event->name) : NULL;

			(*env)->CallStaticVoidMethod(env, this, dispatch, event->wd, (jint)event->mask, name);
			if ((*env)->ExceptionCheck(env)) {
				(*env)->ExceptionDescribe(env);
				(*env)->ExceptionClear(env);
			}
			if (name)
				(*env)->DeleteLocalRef(env, name);
			at += sizeof(*event) + event->len;
		}
	}
}
