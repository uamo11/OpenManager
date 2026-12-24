#ifndef OM_REPLACE_H
#define OM_REPLACE_H
#include <errno.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/param.h>
#include <sys/types.h>
#include <unistd.h>
#ifndef MIN
#define MIN(a,b) ((a)<(b)?(a):(b))
#endif
#define HAVE_VA_COPY 1
#define HAVE_CONSTRUCTOR_ATTRIBUTE 1
#define HAVE_INTPTR_T 1
#define _PUBLIC_
#define TALLOC_BUILD_VERSION_MAJOR 2
#define TALLOC_BUILD_VERSION_MINOR 6
#define TALLOC_BUILD_VERSION_RELEASE 0
#ifndef HAVE_MEMSET_EXPLICIT
static inline void *memset_explicit(void *p, int c, size_t n)
{
	memset(p, c, n);
	__asm__ __volatile__("" : : "r"(p) : "memory");
	return p;
}
#endif
#endif
