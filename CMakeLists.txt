cmake_minimum_required(VERSION 3.21)
project(omarlexy LANGUAGES CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_AUTOMOC ON)
set(CMAKE_AUTORCC ON)
if(NOT CMAKE_BUILD_TYPE)
  set(CMAKE_BUILD_TYPE Release)
endif()

find_package(Qt6 REQUIRED COMPONENTS Core Gui Network Qml Quick QuickControls2 DBus Test)
find_package(OpenSSL REQUIRED)
find_package(PkgConfig REQUIRED)
pkg_check_modules(WAYLAND_CLIENT REQUIRED wayland-client)
pkg_check_modules(QRENCODE REQUIRED libqrencode)
pkg_check_modules(ALSA QUIET alsa)

# Everything but main.cpp, shared by the app and the tests, so each source
# compiles once and a new file in src/ needs no line here.
file(GLOB omarlexy_sources CONFIGURE_DEPENDS src/*.cpp src/*.h)
list(REMOVE_ITEM omarlexy_sources ${CMAKE_SOURCE_DIR}/src/main.cpp)
add_library(omarlexy_core STATIC ${omarlexy_sources})
target_include_directories(omarlexy_core PUBLIC src ${WAYLAND_CLIENT_INCLUDE_DIRS} ${QRENCODE_INCLUDE_DIRS})
target_link_libraries(omarlexy_core PUBLIC
  Qt6::Core Qt6::Gui Qt6::Network Qt6::Qml Qt6::Quick Qt6::QuickControls2 Qt6::DBus
  OpenSSL::SSL OpenSSL::Crypto pam util ${WAYLAND_CLIENT_LIBRARIES} ${QRENCODE_LIBRARIES})
if(ALSA_FOUND)
  target_compile_definitions(omarlexy_core PUBLIC OMARLEXY_HAS_ALSA)
  target_include_directories(omarlexy_core PUBLIC ${ALSA_INCLUDE_DIRS})
  target_link_libraries(omarlexy_core PUBLIC ${ALSA_LIBRARIES})
endif()
target_compile_options(omarlexy_core PUBLIC -Wall -Wextra)

add_executable(omarlexy src/main.cpp src/resources.qrc)
target_link_libraries(omarlexy PRIVATE omarlexy_core)

# The tests load the real Main.qml, so they carry the resources too.
enable_testing()
add_executable(omarlexy_tests tests/omarlexy_tests.cpp src/resources.qrc)
target_link_libraries(omarlexy_tests PRIVATE omarlexy_core Qt6::Test)
add_test(NAME omarlexy_tests COMMAND omarlexy_tests)
set_tests_properties(omarlexy_tests PROPERTIES ENVIRONMENT QT_QPA_PLATFORM=offscreen)

# `cmake --install build --prefix ~/.local` puts the app in the launcher
# before it is packaged; a package installs the same files under /usr.
include(GNUInstallDirs)
install(TARGETS omarlexy RUNTIME DESTINATION ${CMAKE_INSTALL_BINDIR})
install(FILES share/omarlexy.desktop DESTINATION ${CMAKE_INSTALL_DATADIR}/applications)
install(FILES share/omarlexy.svg DESTINATION ${CMAKE_INSTALL_DATADIR}/icons/hicolor/scalable/apps)
install(FILES LICENSE DESTINATION ${CMAKE_INSTALL_DATADIR}/licenses/omarlexy)
install(FILES android/app/build/outputs/apk/debug/app-debug.apk
        DESTINATION ${CMAKE_INSTALL_DATADIR}/omarlexy
        RENAME Omarlexy.apk
        OPTIONAL)
