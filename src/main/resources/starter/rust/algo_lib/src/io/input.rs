use std::io::Read;
use std::str::FromStr;

/// Reads whitespace separated values, `let n: usize = input.read();`, and lines.
pub struct Input {
    source: Box<dyn Read + Send>,
    buf: Vec<u8>,
    at: usize,
    len: usize,
}

impl Input {
    pub fn new(source: Box<dyn Read + Send>) -> Self {
        Self {
            source,
            buf: vec![0; 1 << 16],
            at: 0,
            len: 0,
        }
    }

    /// The next byte, which stays unread; `None` at the end of the input.
    fn peek(&mut self) -> Option<u8> {
        if self.at == self.len {
            self.at = 0;
            self.len = self.source.read(&mut self.buf).unwrap();
            if self.len == 0 {
                return None;
            }
        }
        Some(self.buf[self.at])
    }

    fn skip_whitespace(&mut self) {
        while self.peek().is_some_and(|c| c.is_ascii_whitespace()) {
            self.at += 1;
        }
    }

    /// The next value: what there is up to the next whitespace, parsed.
    pub fn read<T: FromStr>(&mut self) -> T {
        self.skip_whitespace();
        let mut token = Vec::new();
        while let Some(c) = self.peek() {
            if c.is_ascii_whitespace() {
                break;
            }
            token.push(c);
            self.at += 1;
        }
        if token.is_empty() {
            panic!("read past the end of input");
        }
        let token = String::from_utf8_lossy(&token);
        match token.parse() {
            Ok(value) => value,
            Err(_) => panic!("cannot read {:?} as {}", token, std::any::type_name::<T>()),
        }
    }

    /// The rest of the current line, without its end. After `read` took the last value of a line
    /// that is the empty rest of that line.
    pub fn read_line(&mut self) -> String {
        let mut line = Vec::new();
        while let Some(c) = self.peek() {
            self.at += 1;
            if c == b'\n' {
                break;
            }
            line.push(c);
        }
        if line.last() == Some(&b'\r') {
            line.pop();
        }
        String::from_utf8_lossy(&line).into_owned()
    }

    /// Whether only whitespace is left. It waits for the next value or the end of the input.
    pub fn is_exhausted(&mut self) -> bool {
        self.skip_whitespace();
        self.peek().is_none()
    }
}
