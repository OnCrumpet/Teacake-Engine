/* loads saved_files.c into the test's Python, as android-translation-layer has it for its libraries */
#include <stdlib.h>

#include "../src/main-executable/saved_files.h"

__attribute__((constructor)) static void init(void)
{
	saved_files_init(getenv("TEST_APP_DIR"));
}
