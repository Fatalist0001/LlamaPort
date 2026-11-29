#include <jni.h>
#include <android/log.h>

#include <Python.h>
#include <frameobject.h>

#include <atomic>
#include <chrono>
#include <climits>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>
#include <sys/stat.h>
#include <unistd.h>

#define LOG_TAG "PythonJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

std::mutex g_exec_mutex;
bool g_initialized = false;
PyThreadState * g_main_tstate = nullptr;

std::string g_runtime_root;
std::string g_active_sandbox_root;
std::atomic<bool> g_audit_active{false};
std::atomic<bool> g_cancelled{false};
std::chrono::steady_clock::time_point g_deadline;
uint32_t g_trace_counter = 0;

JavaVM * g_vm = nullptr;
jobject g_active_host = nullptr;
jmethodID g_call_tool_mid = nullptr;

std::string jstring_to_utf8(JNIEnv * env, jstring value) {
    if (value == nullptr) return "";
    const jsize length = env->GetStringLength(value);
    const jchar * chars = env->GetStringChars(value, nullptr);
    if (chars == nullptr) return "";
    std::string out;
    out.reserve(static_cast<size_t>(length) * 3);
    for (jsize i = 0; i < length; ++i) {
        uint32_t cp = chars[i];
        if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < length) {
            const uint32_t low = chars[i + 1];
            if (low >= 0xDC00 && low <= 0xDFFF) {
                cp = 0x10000 + ((cp - 0xD800) << 10) + (low - 0xDC00);
                ++i;
            }
        }
        if (cp < 0x80) {
            out += static_cast<char>(cp);
        } else if (cp < 0x800) {
            out += static_cast<char>(0xC0 | (cp >> 6));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else if (cp < 0x10000) {
            out += static_cast<char>(0xE0 | (cp >> 12));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        } else {
            out += static_cast<char>(0xF0 | (cp >> 18));
            out += static_cast<char>(0x80 | ((cp >> 12) & 0x3F));
            out += static_cast<char>(0x80 | ((cp >> 6) & 0x3F));
            out += static_cast<char>(0x80 | (cp & 0x3F));
        }
    }
    env->ReleaseStringChars(value, chars);
    return out;
}

jstring utf8_to_jstring(JNIEnv * env, const std::string & value) {
    std::vector<jchar> utf16;
    utf16.reserve(value.size());
    size_t i = 0;
    while (i < value.size()) {
        const auto b0 = static_cast<unsigned char>(value[i]);
        uint32_t cp = 0xFFFD;
        size_t extra = 0;
        if (b0 < 0x80) {
            cp = b0;
        } else if ((b0 & 0xE0) == 0xC0) {
            cp = b0 & 0x1F;
            extra = 1;
        } else if ((b0 & 0xF0) == 0xE0) {
            cp = b0 & 0x0F;
            extra = 2;
        } else if ((b0 & 0xF8) == 0xF0) {
            cp = b0 & 0x07;
            extra = 3;
        }
        bool valid = extra == 0 || i + extra < value.size();
        for (size_t k = 1; valid && k <= extra; ++k) {
            const auto bn = static_cast<unsigned char>(value[i + k]);
            if ((bn & 0xC0) != 0x80) {
                valid = false;
            } else {
                cp = (cp << 6) | (bn & 0x3F);
            }
        }
        if (!valid) {
            cp = 0xFFFD;
            extra = 0;
        }
        if (cp <= 0xFFFF) {
            utf16.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            utf16.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            utf16.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        }
        i += extra + 1;
    }
    return env->NewString(utf16.data(), static_cast<jsize>(utf16.size()));
}

bool is_subpath_of(const std::string & candidate, const std::string & root) {
    if (root.empty()) return false;
    if (candidate == root) return true;
    if (candidate.size() > root.size() &&
        candidate.compare(0, root.size(), root) == 0 &&
        candidate[root.size()] == '/') {
        return true;
    }
    return false;
}

/**
 * Resolves a possibly-nonexistent path by walking up to the deepest existing
 * ancestor, running realpath() on it, and re-appending normalized remaining
 * segments while rejecting any ".." components in the non-existent tail.
 */
std::string resolve_path_safe(const std::string & raw_path, const std::string & base_dir) {
    if (raw_path.empty()) return "";
    std::string combined;
    if (raw_path[0] == '/') {
        combined = raw_path;
    } else {
        combined = base_dir + "/" + raw_path;
    }

    // Split into components and normalize "." and ".." lexically first.
    std::vector<std::string> parts;
    size_t i = 0;
    while (i < combined.size()) {
        while (i < combined.size() && combined[i] == '/') ++i;
        if (i >= combined.size()) break;
        size_t j = combined.find('/', i);
        std::string seg = (j == std::string::npos)
            ? combined.substr(i)
            : combined.substr(i, j - i);
        i = (j == std::string::npos) ? combined.size() : j;
        if (seg.empty() || seg == ".") continue;
        if (seg == "..") {
            if (!parts.empty()) parts.pop_back();
        } else {
            parts.push_back(seg);
        }
    }

    // Find the deepest existing prefix and resolve symlinks on it via realpath.
    char resolved_buf[PATH_MAX];
    for (size_t k = parts.size(); k > 0; --k) {
        std::string prefix;
        for (size_t m = 0; m < k; ++m) {
            prefix += "/" + parts[m];
        }
        if (realpath(prefix.c_str(), resolved_buf) != nullptr) {
            std::string out(resolved_buf);
            for (size_t m = k; m < parts.size(); ++m) {
                out += "/" + parts[m];
            }
            return out;
        }
    }
    if (realpath("/", resolved_buf) != nullptr) {
        std::string out(resolved_buf);
        if (out == "/") out.clear();
        for (const auto & seg : parts) {
            out += "/" + seg;
        }
        return out.empty() ? "/" : out;
    }
    return "";
}

bool extract_py_path(PyObject * obj, std::string & out) {
    if (obj == nullptr || obj == Py_None || PyLong_Check(obj)) {
        return false; // file descriptor or None
    }
    PyObject * fspath = PyOS_FSPath(obj);
    if (fspath == nullptr) {
        PyErr_Clear();
        return false;
    }
    bool ok = false;
    if (PyUnicode_Check(fspath)) {
        const char * s = PyUnicode_AsUTF8(fspath);
        if (s != nullptr) {
            out = s;
            ok = true;
        }
    } else if (PyBytes_Check(fspath)) {
        char * s = nullptr;
        Py_ssize_t len = 0;
        if (PyBytes_AsStringAndSize(fspath, &s, &len) == 0 && s != nullptr) {
            out.assign(s, static_cast<size_t>(len));
            ok = true;
        }
    }
    Py_DECREF(fspath);
    return ok;
}

bool check_path_allowed(const std::string & raw_path, bool write_intent) {
    if (raw_path == ":memory:" || raw_path.empty()) return true;
    if (!write_intent && (raw_path == "/dev/urandom" || raw_path == "/dev/random" || raw_path == "/dev/null")) {
        return true;
    }
    std::string resolved = resolve_path_safe(raw_path, g_active_sandbox_root);
    if (resolved.empty()) return false;
    if (is_subpath_of(resolved, g_active_sandbox_root)) {
        return true;
    }
    if (!write_intent && is_subpath_of(resolved, g_runtime_root)) {
        return true;
    }
    return false;
}

int sandbox_audit_hook(const char * event, PyObject * args, void *) {
    if (!g_audit_active.load(std::memory_order_relaxed)) {
        return 0;
    }
    if (event == nullptr) return 0;

    // 1. Block process creation, dynamic library loading, and raw sockets.
    if (std::strcmp(event, "os.system") == 0 ||
        std::strncmp(event, "os.exec", 7) == 0 ||
        std::strncmp(event, "os.spawn", 8) == 0 ||
        std::strncmp(event, "os.posix_spawn", 14) == 0 ||
        std::strncmp(event, "os.fork", 7) == 0 ||
        std::strncmp(event, "os.kill", 7) == 0 ||
        std::strcmp(event, "subprocess.Popen") == 0 ||
        std::strcmp(event, "ctypes.dlopen") == 0 ||
        std::strcmp(event, "socket.__new__") == 0 ||
        std::strcmp(event, "socket.connect") == 0 ||
        std::strcmp(event, "socket.bind") == 0) {
        PyErr_Format(
            PyExc_PermissionError,
            "Операция '%s' запрещена в песочнице Python (используйте tool('http_get', ...) для сети)",
            event
        );
        return -1;
    }

    // 2. Check open(path, mode, flags)
    if (std::strcmp(event, "open") == 0 && args != nullptr && PyTuple_Check(args) && PyTuple_Size(args) >= 2) {
        std::string path;
        if (extract_py_path(PyTuple_GetItem(args, 0), path)) {
            bool write_intent = false;
            PyObject * mode_obj = PyTuple_GetItem(args, 1);
            if ( mode_obj != nullptr && PyUnicode_Check(mode_obj)) {
                const char * mode = PyUnicode_AsUTF8(mode_obj);
                if (mode != nullptr) {
                    for (const char * p = mode; *p != '\0'; ++p) {
                        if (*p == 'w' || *p == 'a' || *p == 'x' || *p == '+') {
                            write_intent = true;
                            break;
                        }
                    }
                }
            }
            if (!check_path_allowed(path, write_intent)) {
                PyErr_Format(PyExc_PermissionError, "Доступ вне песочницы чата запрещён: %s", path.c_str());
                return -1;
            }
        }
        return 0;
    }

    // 3. Single-path read/inspect operations
    if (std::strcmp(event, "os.listdir") == 0 ||
        std::strcmp(event, "os.scandir") == 0 ||
        std::strcmp(event, "glob.glob") == 0 ||
        std::strcmp(event, "os.chdir") == 0) {
        if (args != nullptr && PyTuple_Check(args) && PyTuple_Size(args) >= 1) {
            std::string path;
            if (extract_py_path(PyTuple_GetItem(args, 0), path)) {
                bool write_intent = (std::strcmp(event, "os.chdir") == 0);
                if (!check_path_allowed(path, write_intent)) {
                    PyErr_Format(PyExc_PermissionError, "Доступ вне песочницы чата запрещён: %s", path.c_str());
                    return -1;
                }
            }
        }
        return 0;
    }

    // 4. Single-path mutating operations
    if (std::strcmp(event, "os.mkdir") == 0 ||
        std::strcmp(event, "os.remove") == 0 ||
        std::strcmp(event, "os.unlink") == 0 ||
        std::strcmp(event, "os.rmdir") == 0 ||
        std::strcmp(event, "os.chmod") == 0 ||
        std::strcmp(event, "os.utime") == 0 ||
        std::strcmp(event, "os.truncate") == 0 ||
        std::strcmp(event, "shutil.rmtree") == 0 ||
        std::strcmp(event, "sqlite3.connect") == 0) {
        if (args != nullptr && PyTuple_Check(args) && PyTuple_Size(args) >= 1) {
            std::string path;
            if (extract_py_path(PyTuple_GetItem(args, 0), path)) {
                if (!check_path_allowed(path, true)) {
                    PyErr_Format(PyExc_PermissionError, "Доступ вне песочницы чата запрещён: %s", path.c_str());
                    return -1;
                }
            }
        }
        return 0;
    }

    // 5. Two-path operations (rename, replace, symlink, link, copy, move)
    if (std::strcmp(event, "os.rename") == 0 ||
        std::strcmp(event, "os.replace") == 0 ||
        std::strcmp(event, "os.symlink") == 0 ||
        std::strcmp(event, "os.link") == 0 ||
        std::strcmp(event, "shutil.copyfile") == 0 ||
        std::strcmp(event, "shutil.move") == 0) {
        if (args != nullptr && PyTuple_Check(args) && PyTuple_Size(args) >= 2) {
            for (int idx = 0; idx < 2; ++idx) {
                std::string path;
                if (extract_py_path(PyTuple_GetItem(args, idx), path)) {
                    if (!check_path_allowed(path, true)) {
                        PyErr_Format(PyExc_PermissionError, "Доступ вне песочницы чата запрещён: %s", path.c_str());
                        return -1;
                    }
                }
            }
        }
        return 0;
    }

    return 0;
}

int python_trace_hook(PyObject *, PyFrameObject *, int what, PyObject *) {
    if (what == PyTrace_LINE || what == PyTrace_CALL) {
        if (g_cancelled.load(std::memory_order_relaxed)) {
            PyErr_SetString(PyExc_TimeoutError, "Выполнение Python остановлено");
            return -1;
        }
        if ((++g_trace_counter & 0x3Fu) == 0u) {
            if (std::chrono::steady_clock::now() > g_deadline) {
                g_cancelled.store(true, std::memory_order_relaxed);
                PyErr_SetString(PyExc_TimeoutError, "Выполнение Python прервано по таймауту");
                return -1;
            }
        }
    }
    return 0;
}

JNIEnv * current_env() {
    if (g_vm == nullptr) return nullptr;
    JNIEnv * env = nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (g_vm->AttachCurrentThread(&env, nullptr) != JNI_OK) {
            return nullptr;
        }
    }
    return env;
}

PyObject * py_host_call_tool(PyObject *, PyObject * args) {
    const char * name_c = nullptr;
    const char * args_c = "{}";
    if (!PyArg_ParseTuple(args, "s|s", &name_c, &args_c)) {
        return nullptr;
    }
    if (g_active_host == nullptr || g_call_tool_mid == nullptr) {
        PyErr_SetString(PyExc_RuntimeError, "Мост инструментов недоступен");
        return nullptr;
    }
    JNIEnv * env = current_env();
    if (env == nullptr) {
        PyErr_SetString(PyExc_RuntimeError, "Не удалось подключить поток JNI");
        return nullptr;
    }
    jstring jname = utf8_to_jstring(env, name_c != nullptr ? name_c : "");
    jstring jargs = utf8_to_jstring(env, args_c != nullptr ? args_c : "{}");
    auto jresult = static_cast<jstring>(
        env->CallObjectMethod(g_active_host, g_call_tool_mid, jname, jargs)
    );
    env->DeleteLocalRef(jname);
    env->DeleteLocalRef(jargs);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        PyErr_SetString(PyExc_RuntimeError, "Ошибка вызова инструмента через JNI");
        return nullptr;
    }
    std::string raw;
    if (jresult != nullptr) {
        raw = jstring_to_utf8(env, jresult);
        env->DeleteLocalRef(jresult);
    }
    return PyUnicode_FromStringAndSize(raw.data(), static_cast<Py_ssize_t>(raw.size()));
}

PyObject * py_set_audit_active(PyObject *, PyObject * args) {
    int active = 0;
    if (!PyArg_ParseTuple(args, "p", &active)) {
        return nullptr;
    }
    g_audit_active.store(active != 0, std::memory_order_relaxed);
    if (active != 0) {
        g_trace_counter = 0;
        PyEval_SetTrace(python_trace_hook, nullptr);
    } else {
        PyEval_SetTrace(nullptr, nullptr);
    }
    Py_RETURN_NONE;
}

PyMethodDef g_bridge_methods[] = {
    {"_host_call_tool", py_host_call_tool, METH_VARARGS, "Invoke host tool via JNI"},
    {"_set_audit_active", py_set_audit_active, METH_VARARGS, "Toggle sandbox audit and trace"},
    {nullptr, nullptr, 0, nullptr}
};

const char * kBootstrapCode = R"PY(
import ast
import builtins
import io
import json
import os
import sys
import traceback

MAX_OUTPUT_CHARS = 32768

class _BoundedWriter(io.TextIOBase):
    def __init__(self):
        self._chunks = []
        self._size = 0
        self._truncated = False

    def write(self, s):
        if not isinstance(s, str):
            s = str(s)
        if self._truncated:
            return len(s)
        rem = MAX_OUTPUT_CHARS - self._size
        if len(s) > rem:
            if rem > 0:
                self._chunks.append(s[:rem])
                self._size += rem
            self._chunks.append("\n[truncated]")
            self._truncated = True
        else:
            self._chunks.append(s)
            self._size += len(s)
        return len(s)

    def flush(self):
        pass

    def getvalue(self):
        return "".join(self._chunks)

def _tool_helper(name, args=None, **kwargs):
    payload = {}
    if isinstance(args, dict):
        payload.update(args)
    elif isinstance(args, str) and args.strip():
        payload.update(json.loads(args))
    if kwargs:
        payload.update(kwargs)
    raw = builtins._host_call_tool(str(name), json.dumps(payload, ensure_ascii=False))
    res = json.loads(raw)
    if not res.get("ok", False):
        raise RuntimeError(res.get("error") or f"Инструмент {name} завершился с ошибкой")
    return res.get("result", "")

builtins.tool = _tool_helper

def __llamaport_run(sandbox_root, code_str, file_rel, argv_json):
    os.makedirs(sandbox_root, exist_ok=True)
    os.chdir(sandbox_root)

    # Keep sys.path clean: sandbox_root first, then runtime paths.
    clean_paths = [sandbox_root]
    for p in sys.path:
        if p and not p.startswith(os.path.dirname(sandbox_root)):
            if p not in clean_paths:
                clean_paths.append(p)
    sys.path[:] = clean_paths

    # Evict cached modules loaded from any chat sandbox so file edits take effect immediately.
    sandboxes_parent = os.path.dirname(sandbox_root)
    for mod_name, mod in list(sys.modules.items()):
        mod_file = getattr(mod, "__file__", None)
        if isinstance(mod_file, str) and (mod_file.startswith(sandbox_root) or mod_file.startswith(sandboxes_parent)):
            sys.modules.pop(mod_name, None)

    try:
        sys.argv = json.loads(argv_json) if argv_json else [""]
    except Exception:
        sys.argv = [""]

    buf = _BoundedWriter()
    old_stdout, old_stderr = sys.stdout, sys.stderr
    sys.stdout = buf
    sys.stderr = buf
    ok = True
    err_text = ""

    ns = {
        "__name__": "__main__",
        "__package__": None,
        "__builtins__": builtins,
        "tool": _tool_helper,
    }

    try:
        builtins._set_audit_active(True)
        if file_rel:
            target = os.path.abspath(os.path.join(sandbox_root, file_rel))
            ns["__file__"] = target
            if sys.argv == [""]:
                sys.argv = [file_rel]
            with open(target, "r", encoding="utf-8") as f:
                source = f.read()
            code_obj = compile(source, file_rel, "exec")
            exec(code_obj, ns, ns)
        else:
            ns["__file__"] = "<sandbox>"
            tree = ast.parse(code_str, filename="<python>", mode="exec")
            if tree.body and isinstance(tree.body[-1], ast.Expr):
                last_expr = ast.Expression(tree.body.pop().value)
                ast.fix_missing_locations(tree)
                ast.fix_missing_locations(last_expr)
                if tree.body:
                    exec(compile(tree, "<python>", "exec"), ns, ns)
                val = eval(compile(last_expr, "<python>", "eval"), ns, ns)
                if val is not None:
                    out_so_far = buf.getvalue()
                    if out_so_far and not out_so_far.endswith("\n"):
                        buf.write("\n")
                    buf.write(repr(val))
            else:
                exec(compile(tree, "<python>", "exec"), ns, ns)
    except BaseException as exc:
        ok = False
        tb_lines = []
        tb = exc.__traceback__
        while tb is not None:
            frame_file = tb.tb_frame.f_code.co_filename
            if frame_file != "<bootstrap>":
                tb_lines.extend(traceback.format_tb(tb, limit=1))
            tb = tb.tb_next
        exc_only = "".join(traceback.format_exception_only(type(exc), exc)).strip()
        if tb_lines:
            err_text = "Traceback (most recent call last):\n" + "".join(tb_lines) + exc_only
        else:
            err_text = exc_only
    finally:
        builtins._set_audit_active(False)
        sys.stdout = old_stdout
        sys.stderr = old_stderr

    output = buf.getvalue().rstrip("\n")
    if ok:
        return json.dumps({"ok": True, "output": output}, ensure_ascii=False)
    else:
        combined = (output + "\n" + err_text).strip() if output else err_text
        return json.dumps({"ok": False, "error": combined}, ensure_ascii=False)
)PY";

} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_llamaport_app_PythonBridge_nativeInit(
    JNIEnv * env,
    jclass,
    jstring jstdlib_zip,
    jstring jdynload_dir,
    jstring jruntime_dir
) {
    std::lock_guard<std::mutex> lock(g_exec_mutex);
    if (g_initialized) {
        return JNI_TRUE;
    }
    env->GetJavaVM(&g_vm);

    std::string stdlib_zip = jstring_to_utf8(env, jstdlib_zip);
    std::string dynload_dir = jstring_to_utf8(env, jdynload_dir);
    std::string runtime_dir = jstring_to_utf8(env, jruntime_dir);

    char resolved_rt[PATH_MAX];
    if (realpath(runtime_dir.c_str(), resolved_rt) != nullptr) {
        g_runtime_root = resolved_rt;
    } else {
        g_runtime_root = runtime_dir;
    }

    PyPreConfig preconfig;
    PyPreConfig_InitIsolatedConfig(&preconfig);
    preconfig.utf8_mode = 1;
    PyStatus pre_status = Py_PreInitialize(&preconfig);
    if (PyStatus_Exception(pre_status)) {
        LOGE("Py_PreInitialize failed: %s", pre_status.err_msg ? pre_status.err_msg : "unknown");
        return JNI_FALSE;
    }

    PyConfig config;
    PyConfig_InitIsolatedConfig(&config);
    config.site_import = 0;
    config.install_signal_handlers = 0;
    config.write_bytecode = 0;
    config.module_search_paths_set = 1;

    wchar_t * w_stdlib = Py_DecodeLocale(stdlib_zip.c_str(), nullptr);
    wchar_t * w_dynload = Py_DecodeLocale(dynload_dir.c_str(), nullptr);
    if (w_stdlib != nullptr) {
        PyWideStringList_Append(&config.module_search_paths, w_stdlib);
        PyMem_RawFree(w_stdlib);
    }
    if (w_dynload != nullptr) {
        PyWideStringList_Append(&config.module_search_paths, w_dynload);
        PyMem_RawFree(w_dynload);
    }

    PyStatus status = Py_InitializeFromConfig(&config);
    PyConfig_Clear(&config);
    if (PyStatus_Exception(status)) {
        LOGE("Py_InitializeFromConfig failed: %s", status.err_msg ? status.err_msg : "unknown");
        return JNI_FALSE;
    }

    // Attach helper methods to builtins module.
    PyObject * builtins = PyEval_GetBuiltins();
    if (builtins != nullptr) {
        for (const PyMethodDef * def = g_bridge_methods; def->ml_name != nullptr; ++def) {
            PyObject * fn = PyCFunction_New(const_cast<PyMethodDef *>(def), nullptr);
            if (fn != nullptr) {
                PyDict_SetItemString(builtins, def->ml_name, fn);
                Py_DECREF(fn);
            }
        }
    }

    if (PySys_AddAuditHook(sandbox_audit_hook, nullptr) < 0) {
        LOGE("PySys_AddAuditHook failed");
        PyErr_Clear();
        return JNI_FALSE;
    }

    PyObject * main_mod = PyImport_AddModule("__main__");
    PyObject * main_dict = PyModule_GetDict(main_mod);
    PyObject * code_obj = Py_CompileString(kBootstrapCode, "<bootstrap>", Py_file_input);
    if (code_obj == nullptr) {
        PyErr_Print();
        return JNI_FALSE;
    }
    PyObject * eval_res = PyEval_EvalCode(code_obj, main_dict, main_dict);
    Py_DECREF(code_obj);
    if (eval_res == nullptr) {
        PyErr_Print();
        return JNI_FALSE;
    }
    Py_DECREF(eval_res);

    g_main_tstate = PyEval_SaveThread();
    g_initialized = true;
    LOGI("CPython 3.12 initialized successfully (runtime=%s)", g_runtime_root.c_str());
    return JNI_TRUE;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_llamaport_app_PythonBridge_nativeEval(
    JNIEnv * env,
    jclass,
    jobject host,
    jstring jsandbox_dir,
    jstring jcode,
    jstring jfile_rel,
    jstring jargv_json,
    jlong timeout_ms
) {
    std::lock_guard<std::mutex> lock(g_exec_mutex);
    if (!g_initialized) {
        return utf8_to_jstring(env, "{\"ok\":false,\"error\":\"Python не инициализирован\"}");
    }

    std::string sandbox_dir = jstring_to_utf8(env, jsandbox_dir);
    std::string code = jstring_to_utf8(env, jcode);
    std::string file_rel = jstring_to_utf8(env, jfile_rel);
    std::string argv_json = jstring_to_utf8(env, jargv_json);

    mkdir(sandbox_dir.c_str(), 0700);
    char resolved_sb[PATH_MAX];
    if (realpath(sandbox_dir.c_str(), resolved_sb) != nullptr) {
        g_active_sandbox_root = resolved_sb;
    } else {
        g_active_sandbox_root = sandbox_dir;
    }

    g_cancelled.store(false, std::memory_order_relaxed);
    g_audit_active.store(false, std::memory_order_relaxed);
    g_deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms > 0 ? timeout_ms : 12000);

    jobject host_global = nullptr;
    jmethodID call_mid = nullptr;
    if (host != nullptr) {
        host_global = env->NewGlobalRef(host);
        jclass cls = env->GetObjectClass(host);
        call_mid = env->GetMethodID(cls, "callTool", "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;");
        env->DeleteLocalRef(cls);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
    }
    g_active_host = host_global;
    g_call_tool_mid = call_mid;

    PyGILState_STATE gstate = PyGILState_Ensure();
    std::string payload = "{\"ok\":false,\"error\":\"Внутренняя ошибка выполнения Python\"}";

    PyObject * main_mod = PyImport_AddModule("__main__");
    PyObject * main_dict = main_mod != nullptr ? PyModule_GetDict(main_mod) : nullptr;
    PyObject * run_fn = main_dict != nullptr ? PyDict_GetItemString(main_dict, "__llamaport_run") : nullptr;

    if (run_fn != nullptr && PyCallable_Check(run_fn)) {
        PyObject * py_sb = PyUnicode_FromString(g_active_sandbox_root.c_str());
        PyObject * py_code = PyUnicode_FromStringAndSize(code.data(), static_cast<Py_ssize_t>(code.size()));
        PyObject * py_file = PyUnicode_FromString(file_rel.c_str());
        PyObject * py_argv = PyUnicode_FromString(argv_json.c_str());
        PyObject * res = PyObject_CallFunctionObjArgs(run_fn, py_sb, py_code, py_file, py_argv, nullptr);
        Py_XDECREF(py_sb);
        Py_XDECREF(py_code);
        Py_XDECREF(py_file);
        Py_XDECREF(py_argv);

        if (res != nullptr) {
            if (PyUnicode_Check(res)) {
                const char * str = PyUnicode_AsUTF8(res);
                if (str != nullptr) {
                    payload = str;
                }
            }
            Py_DECREF(res);
        } else {
            PyErr_Clear();
            payload = "{\"ok\":false,\"error\":\"Не удалось выполнить скрипт Python\"}";
        }
    }

    g_audit_active.store(false, std::memory_order_relaxed);
    PyEval_SetTrace(nullptr, nullptr);
    PyGILState_Release(gstate);

    g_active_host = nullptr;
    g_call_tool_mid = nullptr;
    if (host_global != nullptr) {
        env->DeleteGlobalRef(host_global);
    }

    return utf8_to_jstring(env, payload);
}

extern "C" JNIEXPORT void JNICALL
Java_com_llamaport_app_PythonBridge_nativeCancel(JNIEnv *, jclass) {
    g_cancelled.store(true, std::memory_order_relaxed);
}
