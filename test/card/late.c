/* Loaded by test.cpp only after the redirection is in place. */
#include <stdio.h>

int lateWrite(const char* path)
{
    FILE* file = fopen(path, "w");
    return file && fputs("late", file) >= 0 && fclose(file) == 0 ? 0 : -1;
}
