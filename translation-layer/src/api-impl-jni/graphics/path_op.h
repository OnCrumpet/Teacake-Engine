#ifndef PATH_OP_H
#define PATH_OP_H

#include <gsk/gsk.h>

G_BEGIN_DECLS

enum atl_path_op {
	ATL_PATH_OP_DIFFERENCE,
	ATL_PATH_OP_INTERSECT,
	ATL_PATH_OP_UNION,
	ATL_PATH_OP_XOR,
};

/* A path without overlaps that covers what the operation leaves; path 1 is what a difference takes path 2 from */
GskPath *atl_path_op(GskPath *path1, GskFillRule fill_rule1, GskPath *path2, GskFillRule fill_rule2, enum atl_path_op op);

G_END_DECLS

#endif
