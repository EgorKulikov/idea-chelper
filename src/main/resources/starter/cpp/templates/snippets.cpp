// The short pieces the templates are filled with. Each starts at its "//=== name" line and runs to the
// next one; blank lines at its end are dropped. A file of that name next to this one (single.cpp,
// main/file_in.cpp) is used instead of the piece if it is there.
//
// single, multi_number, multi_eof: $INVOKE, by how the tests of the task are read
// classic, interactive: $INTERACTIVE
// main/stdin, main/file_in, main/regex: $INPUT, by where the input of the task comes from
// main/stdout, main/file_out: $OUTPUT
//
// A task that reads or writes a file does so on the judge only: built here, where LOCAL is defined,
// it uses the standard streams as every other task does, which is where the tester gives it a test.

//=== single
    solve();

//=== multi_number
    int tests;
    cin >> tests;
    while (tests-- > 0) {
        solve();
    }

//=== multi_eof
    while (cin >> ws, cin.peek() != EOF) {
        solve();
    }

//=== classic
    ios::sync_with_stdio(false);
    cin.tie(nullptr);

//=== interactive
    // an interactive task: cin stays tied to cout, so that what is printed is sent before reading

//=== main/stdin

//=== main/stdout

//=== main/file_in
#ifndef LOCAL
    freopen("$IN_FILE", "r", stdin);
#endif

//=== main/file_out
#ifndef LOCAL
    freopen("$OUT_FILE", "w", stdout);
#endif

//=== main/regex
#ifndef LOCAL
    {
        // the input is the file of this directory with a name like that, the newest of them
        string found;
        filesystem::file_time_type written;
        for (const auto& entry : filesystem::directory_iterator(".")) {
            string name = entry.path().filename().string();
            if (regex_match(name, regex("$PATTERN")) && (found.empty() || entry.last_write_time() > written)) {
                found = name;
                written = entry.last_write_time();
            }
        }
        freopen(found.c_str(), "r", stdin);
    }
#endif
