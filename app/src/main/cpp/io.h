// Files: the .ink project format, PNG and layered PSD.
#pragma once
#include "engine.h"

namespace ink {

struct Io {
    // Writes the document to `path`. If `path` is already this document's file, only tiles
    // that changed are appended, followed by a new index. An interrupted save leaves the
    // previous index intact, so the file always opens.
    static bool saveInk(Engine& e, const std::string& path, std::string& err);
    static bool loadInk(Engine& e, const std::string& path, std::string& err);
    static bool verifyInk(const std::string& path, std::string& err);
    static bool exportPng(Engine& e, const std::string& path, bool transparent, int layerId, std::string& err);
    static bool exportPsd(Engine& e, const std::string& path, std::string& err);
    static bool importPsd(Engine& e, const std::string& path, std::string& err);
};

}  // namespace ink
