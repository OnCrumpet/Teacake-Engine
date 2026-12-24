/* The boolean operations of android.graphics.Path. GSK has none; Clipper2 computes them on polygons, so the curves
 * become lines that are close enough to them for the size of the path. */
#include <algorithm>
#include <cmath>

#include <gsk/gsk.h>

#include <clipper2/clipper.engine.h>

#include "path_op.h"

using namespace Clipper2Lib;

struct flattener {
	PathsD paths;
	double tolerance;
};

/* the number of lines for a curve whose second differences are at most d: their distance to it is d / (8 n^2) times
 * the degree's factor */
static int line_count(double d, double tolerance)
{
	return std::clamp((int)std::ceil(std::sqrt(d / tolerance)), 1, 256);
}

static gboolean add_segment(GskPathOperation op, const graphene_point_t *p, gsize n_pts, float weight, gpointer data)
{
	flattener *f = (flattener *)data;
	switch (op) {
		case GSK_PATH_MOVE:
			f->paths.emplace_back();
			f->paths.back().emplace_back(p[0].x, p[0].y);
			break;
		case GSK_PATH_CLOSE:
			break; // polygons are closed
		case GSK_PATH_LINE:
			f->paths.back().emplace_back(p[1].x, p[1].y);
			break;
		case GSK_PATH_QUAD: {
			int n = line_count(std::hypot(p[0].x - 2 * p[1].x + p[2].x, p[0].y - 2 * p[1].y + p[2].y) / 4, f->tolerance);
			for (int i = 1; i <= n; i++) {
				double t = (double)i / n, s = 1 - t;
				f->paths.back().emplace_back(s * s * p[0].x + 2 * s * t * p[1].x + t * t * p[2].x,
				                             s * s * p[0].y + 2 * s * t * p[1].y + t * t * p[2].y);
			}
			break;
		}
		case GSK_PATH_CUBIC: {
			double d = std::max(std::hypot(p[0].x - 2 * p[1].x + p[2].x, p[0].y - 2 * p[1].y + p[2].y),
			                    std::hypot(p[1].x - 2 * p[2].x + p[3].x, p[1].y - 2 * p[2].y + p[3].y));
			int n = line_count(d * 3 / 4, f->tolerance);
			for (int i = 1; i <= n; i++) {
				double t = (double)i / n, s = 1 - t;
				double a = s * s * s, b = 3 * s * s * t, c = 3 * s * t * t, e = t * t * t;
				f->paths.back().emplace_back(a * p[0].x + b * p[1].x + c * p[2].x + e * p[3].x,
				                             a * p[0].y + b * p[1].y + c * p[2].y + e * p[3].y);
			}
			break;
		}
		case GSK_PATH_CONIC: {
			double d = std::hypot(p[0].x - 2 * p[1].x + p[2].x, p[0].y - 2 * p[1].y + p[2].y);
			int n = line_count(d * std::max(1.f, weight) / 4, f->tolerance);
			for (int i = 1; i <= n; i++) {
				double t = (double)i / n, s = 1 - t;
				double a = s * s, b = 2 * s * t * weight, c = t * t, w = a + b + c;
				f->paths.back().emplace_back((a * p[0].x + b * p[1].x + c * p[2].x) / w,
				                             (a * p[0].y + b * p[1].y + c * p[2].y) / w);
			}
			break;
		}
	}
	return TRUE;
}

/* The path as polygons that do not overlap: the outer ones wind once, the holes back */
static PathsD polygons(GskPath *path, GskFillRule fill_rule, double tolerance, int precision)
{
	flattener f = {{}, tolerance};
	gsk_path_foreach(path, (GskPathForeachFlags)(GSK_PATH_FOREACH_ALLOW_QUAD | GSK_PATH_FOREACH_ALLOW_CUBIC | GSK_PATH_FOREACH_ALLOW_CONIC), add_segment, &f);
	PathsD result;
	ClipperD clipper(precision);
	clipper.AddSubject(f.paths);
	clipper.Execute(ClipType::Union, fill_rule == GSK_FILL_RULE_EVEN_ODD ? FillRule::EvenOdd : FillRule::NonZero, result);
	return result;
}

extern "C" GskPath *atl_path_op(GskPath *path1, GskFillRule fill_rule1, GskPath *path2, GskFillRule fill_rule2, enum atl_path_op op)
{
	graphene_rect_t bounds1, bounds2;
	double size = 0;
	if (gsk_path_get_bounds(path1, &bounds1))
		size = std::max(bounds1.size.width, bounds1.size.height);
	if (gsk_path_get_bounds(path2, &bounds2))
		size = std::max<double>(size, std::max(bounds2.size.width, bounds2.size.height));
	/* paths of icons are often a few units large and drawn scaled up */
	double tolerance = std::clamp(size / 10000, 1e-4, 0.05);
	int precision = size < 100 ? 6 : 4;
	static const ClipType clip_types[] = {ClipType::Difference, ClipType::Intersection, ClipType::Union, ClipType::Xor};

	GskPathBuilder *builder = gsk_path_builder_new();
	try {
		PathsD result;
		ClipperD clipper(precision);
		clipper.AddSubject(polygons(path1, fill_rule1, tolerance, precision));
		clipper.AddClip(polygons(path2, fill_rule2, tolerance, precision));
		clipper.Execute(clip_types[op], FillRule::NonZero, result);
		for (const PathD &polygon : result) {
			for (size_t i = 0; i < polygon.size(); i++) {
				if (i == 0)
					gsk_path_builder_move_to(builder, polygon[i].x, polygon[i].y);
				else
					gsk_path_builder_line_to(builder, polygon[i].x, polygon[i].y);
			}
			gsk_path_builder_close(builder);
		}
	} catch (const Clipper2Exception &e) { // coordinates beyond what it can handle
		g_warning("Path.op(): %s", e.what());
	}
	return gsk_path_builder_free_to_path(builder);
}
