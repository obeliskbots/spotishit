# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.

cmake_minimum_required(VERSION 3.22.1)
project(spotmemory C)

add_library(spotmemory SHARED native_memory.c)
target_link_options(spotmemory PRIVATE "-Wl,-z,max-page-size=16384")
target_link_libraries(spotmemory log)
