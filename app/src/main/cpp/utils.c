#include <getopt.h>
#include <stdlib.h>
#include <string.h>

#include "byedpi/params.h"
#include "error.h"
#include "utils.h"

struct params default_params;

void reset_params(void) {
    clear_params();
    params = default_params;
}

int ciadpi_main(int argc, char **argv);

int parse_args(int argc, char **argv) {
    optind = 1;
    optreset = 1;
    return ciadpi_main(argc, argv);
}
