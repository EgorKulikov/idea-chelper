// The short pieces the templates are filled with. Each starts at its "//=== name" line and runs to the
// next one; blank lines at its end are dropped. A file of that name next to this one (single.cpp,
// main/file_in.cpp) is used instead of the piece if it is there.
//
// single, multi_number, multi_eof: $INVOKE, by how the tests of the task are read
// classic, interactive: $INTERACTIVE
// main/stdin, main/file_in: $INPUT, by where the input of the task comes from
// main/stdout, main/file_out: $OUTPUT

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
    freopen("$IN_FILE", "r", stdin);

//=== main/file_out
    freopen("$OUT_FILE", "w", stdout);
