// Linked into the programs of a task that Visual C++ builds here, and never into a submission.
//
// A debug build of that compiler tells of abort(), of a failed assert and of what its library finds wrong
// in a window, and waits there for a button: a solution run by the tester would never end. Here they are
// said to the standard error instead, and the program ends with the exit code of a failure. Under a
// debugger nothing is changed: the window is how one gets to the place.
#ifdef _MSC_VER
#include <crtdbg.h>
#include <cstdlib>
#include <windows.h>

namespace {
struct Quiet {
    Quiet() {
        if (IsDebuggerPresent()) {
            return;
        }
        _set_abort_behavior(0, _WRITE_ABORT_MSG);
        const int types[] = {_CRT_WARN, _CRT_ERROR, _CRT_ASSERT};
        for (int type : types) {
            _CrtSetReportMode(type, _CRTDBG_MODE_FILE);
            _CrtSetReportFile(type, _CRTDBG_FILE_STDERR);
        }
        SetErrorMode(SEM_FAILCRITICALERRORS | SEM_NOGPFAULTERRORBOX);
    }
} quiet;
}  // namespace
#endif
