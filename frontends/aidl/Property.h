// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <sys/system_properties.h>

#include <cstdint>
#include <functional>
#include <thread>
#include <utility>

namespace shannond::hal {

// Runs fn now and after every change of the property, for as long as the
// service runs
inline void follow(const char *property, std::function<void()> fn)
{
    std::thread([property, fn = std::move(fn)] {
        uint32_t global = 0;
        uint32_t serial = 0;
        for (;;) {
            fn();
            // Until the property exists, any property change wakes this
            if (const prop_info *info = __system_property_find(property))
                __system_property_wait(info, serial, &serial, nullptr);
            else
                __system_property_wait(nullptr, global, &global, nullptr);
        }
    }).detach();
}

}  // namespace shannond::hal
