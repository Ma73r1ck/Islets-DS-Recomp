/* Stands in for libiconv: lld loads libxml2 for Windows manifests only, and nothing here ever converts text. */
#include <errno.h>
#include <stddef.h>
void *libiconv_open(const char *to, const char *from) { (void)to; (void)from; errno = EINVAL; return (void *)-1; }
size_t libiconv(void *c, char **i, size_t *il, char **o, size_t *ol) { (void)c; (void)i; (void)il; (void)o; (void)ol; errno = EBADF; return (size_t)-1; }
int libiconv_close(void *c) { (void)c; return 0; }
