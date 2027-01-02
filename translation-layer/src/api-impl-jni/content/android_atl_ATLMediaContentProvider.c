#include "../defines.h"
#include "../util.h"
#include "../../main-executable/saved_files.h"
#include "../generated_headers/android_atl_ATLMediaContentProvider.h"

/* files that the user added to the folders since the app was started */
JNIEXPORT void JNICALL Java_android_atl_ATLMediaContentProvider_native_1update_1links(JNIEnv *env, jclass class)
{
	saved_files_update(get_app_data_dir());
}

/* the files that Android has in /system */
JNIEXPORT jstring JNICALL Java_android_atl_ATLMediaContentProvider_native_1system_1dir(JNIEnv *env, jclass class)
{
	char *dir = atl_install_path(ATL_DATADIR "/atl/system");
	jstring result = _JSTRING(dir);
	g_free(dir);
	return result;
}

/* the user's folder whose files an external storage directory, as "Pictures", has links to */
JNIEXPORT jstring JNICALL Java_android_atl_ATLMediaContentProvider_native_1user_1folder(JNIEnv *env, jclass class, jstring name_jstr)
{
	const char *name = (*env)->GetStringUTFChars(env, name_jstr, NULL);
	const char *folder = saved_files_user_folder(name);
	(*env)->ReleaseStringUTFChars(env, name_jstr, name);
	return folder ? _JSTRING(folder) : NULL;
}
