cmake_minimum_required(VERSION 3.21)
project(omalexy LANGUAGES CXX)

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
pkg_check_modules(XKBCOMMON REQUIRED xkbcommon)
pkg_check_modules(QRENCODE REQUIRED libqrencode)
pkg_check_modules(ALSA QUIET alsa)
pkg_check_modules(FUSE3 QUIET fuse3)

# Everything but main.cpp, shared by the app and the tests, so each source
# compiles once and a new file in src/ needs no line here.
file(GLOB omalexy_sources CONFIGURE_DEPENDS src/*.cpp src/*.h)
list(REMOVE_ITEM omalexy_sources ${CMAKE_SOURCE_DIR}/src/main.cpp)
add_library(omalexy_core STATIC ${omalexy_sources})
target_include_directories(omalexy_core PUBLIC src ${WAYLAND_CLIENT_INCLUDE_DIRS} ${XKBCOMMON_INCLUDE_DIRS} ${QRENCODE_INCLUDE_DIRS})
target_link_libraries(omalexy_core PUBLIC
  Qt6::Core Qt6::Gui Qt6::Network Qt6::Qml Qt6::Quick Qt6::QuickControls2 Qt6::DBus
  OpenSSL::SSL OpenSSL::Crypto pam util ${WAYLAND_CLIENT_LIBRARIES} ${XKBCOMMON_LIBRARIES} ${QRENCODE_LIBRARIES})
if(ALSA_FOUND)
  target_compile_definitions(omalexy_core PUBLIC OMALEXY_HAS_ALSA)
  target_include_directories(omalexy_core PUBLIC ${ALSA_INCLUDE_DIRS})
  target_link_libraries(omalexy_core PUBLIC ${ALSA_LIBRARIES})
endif()
if(FUSE3_FOUND)
  target_compile_definitions(omalexy_core PUBLIC OMALEXY_HAS_FUSE3)
  target_include_directories(omalexy_core PUBLIC ${FUSE3_INCLUDE_DIRS})
  target_link_libraries(omalexy_core PUBLIC ${FUSE3_LIBRARIES})
endif()
target_compile_options(omalexy_core PUBLIC -Wall -Wextra)

add_executable(omalexy src/main.cpp src/resources.qrc)
target_link_libraries(omalexy PRIVATE omalexy_core)

# The tests load the real Main.qml, so they carry the resources too.
enable_testing()
add_executable(omalexy_tests tests/omalexy_tests.cpp src/resources.qrc)
target_link_libraries(omalexy_tests PRIVATE omalexy_core Qt6::Test)
add_test(NAME omalexy_tests COMMAND omalexy_tests)
set_tests_properties(omalexy_tests PROPERTIES ENVIRONMENT QT_QPA_PLATFORM=offscreen)

# `cmake --install build --prefix ~/.local` puts the app in the launcher
# before it is packaged; a package installs the same files under /usr.
include(GNUInstallDirs)
option(OMALEXY_INCLUDE_DEBUG_APK "Bundle debug APK if no release APK is provided" ON)
set(OMALEXY_APK "" CACHE FILEPATH "Optional path to a signed release Omalexy.apk to bundle")

configure_file(
  ${CMAKE_SOURCE_DIR}/share/omalexy.service.in
  ${CMAKE_BINARY_DIR}/omalexy.service
  @ONLY
)

install(TARGETS omalexy RUNTIME DESTINATION ${CMAKE_INSTALL_BINDIR})
install(PROGRAMS share/omalexy-pam-auth share/omalexy-setup-pam share/omalexy-native-host share/omalexy-browser share/omalexy-install-browser-handoff share/omalexy-install-plugins
        DESTINATION ${CMAKE_INSTALL_BINDIR})
install(PROGRAMS share/tts_worker.py DESTINATION ${CMAKE_INSTALL_DATADIR}/omalexy)
install(DIRECTORY share/browser-extension DESTINATION ${CMAKE_INSTALL_DATADIR}/omalexy)
install(DIRECTORY share/omarchy-plugins DESTINATION ${CMAKE_INSTALL_DATADIR}/omalexy)
install(FILES ${CMAKE_BINARY_DIR}/omalexy.service DESTINATION ${CMAKE_INSTALL_LIBDIR}/systemd/user)
install(FILES share/omalexy.desktop share/omalexy-send.desktop DESTINATION ${CMAKE_INSTALL_DATADIR}/applications)
install(FILES share/omalexy.svg DESTINATION ${CMAKE_INSTALL_DATADIR}/icons/hicolor/scalable/apps)
install(FILES LICENSE DESTINATION ${CMAKE_INSTALL_DATADIR}/licenses/omalexy)
if(OMALEXY_APK AND EXISTS "${OMALEXY_APK}")
  install(FILES "${OMALEXY_APK}"
          DESTINATION ${CMAKE_INSTALL_DATADIR}/omalexy
          RENAME Omalexy.apk)
elseif(EXISTS "${CMAKE_SOURCE_DIR}/android/app/build/outputs/apk/release/app-release.apk")
  install(FILES android/app/build/outputs/apk/release/app-release.apk
          DESTINATION ${CMAKE_INSTALL_DATADIR}/omalexy
          RENAME Omalexy.apk)
elseif(OMALEXY_INCLUDE_DEBUG_APK)
  install(FILES android/app/build/outputs/apk/debug/app-debug.apk
          DESTINATION ${CMAKE_INSTALL_DATADIR}/omalexy
          RENAME Omalexy.apk
          OPTIONAL)
endif()
