#ifndef AV_INPUT_H
#define AV_INPUT_H

#include <jni.h>
#include <stdbool.h>
#include <stdint.h>

#include <libavformat/avformat.h>

/* a region of a file descriptor, like setDataSource(FileDescriptor, long, long); or, if data_source is set (a
 * global reference), a MediaDataSource, read with readAt() (fd and offset unused) */
struct fd_region {
	int fd;
	int64_t offset;
	int64_t length;
	int64_t position;
	jobject data_source;
};

/* opens the file at path, or the fd region if path is NULL; *io is the region's AVIOContext */
AVFormatContext *open_input(const char *path, struct fd_region *region, AVIOContext **io);
/* the same with options of avformat_open_input() (e.g. "headers" of http), may be NULL */
AVFormatContext *open_input_options(const char *path, struct fd_region *region, AVIOContext **io, AVDictionary **options);
/* format may be NULL (open failed), the region's io is freed anyway */
void close_input(AVFormatContext *format, AVIOContext *io);

bool is_mp4(AVFormatContext *format);
/* the "mime" of the container as AOSP's extractors set it; NULL if they set none */
const char *container_mime(AVFormatContext *format);
/* how far the frames are to be turned for display, in degrees clockwise: 0, 90, 180 or 270 */
int video_rotation(const AVCodecParameters *par);

#endif
