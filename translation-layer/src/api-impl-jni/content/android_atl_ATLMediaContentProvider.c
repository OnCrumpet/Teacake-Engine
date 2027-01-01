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
