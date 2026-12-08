use std::fs::File;
use std::io::Read;

/// Reads whitespace separated values: `let n: usize = input.read();`, `let a: Vec<i64> = input.read_vec(n);`.
pub struct Input {
    source: Option<Box<dyn Read + Send>>,
    buf: Vec<u8>,
    at: usize,
    len: usize,
}

impl Input {
    const BUF_SIZE: usize = 1 << 16;

    /// Reads what is in memory already.
    pub fn slice(input: &[u8]) -> Self {
        Self {
            source: None,
            buf: input.to_vec(),
            at: 0,
            len: input.len(),
        }
    }

    pub fn stdin() -> Self {
        Self::delegate(std::io::stdin())
    }

    pub fn file(file: File) -> Self {
        Self::delegate(file)
    }

    pub fn delegate(reader: impl Read + Send + 'static) -> Self {
        Self {
            source: Some(Box::new(reader)),
            buf: vec![0; Self::BUF_SIZE],
            at: 0,
            len: 0,
        }
    }

    /// Whether there is a byte to read. Asks the source for more only when everything it gave
    /// was read, so an interactive solution is never kept waiting for more than it needs.
    fn refill(&mut self) -> bool {
        if self.at < self.len {
            return true;
        }
        match &mut self.source {
            Some(source) => {
                self.at = 0;
                self.len = source.read(&mut self.buf).unwrap();
                self.len != 0
            }
            None => false,
        }
    }

    /// The next byte; the end of a line is always `\n`, however the input has it.
    pub fn get(&mut self) -> Option<u8> {
        if !self.refill() {
            return None;
        }
        let res = self.buf[self.at];
        self.at += 1;
        if res == b'\r' {
            if self.refill() && self.buf[self.at] == b'\n' {
                self.at += 1;
            }
            return Some(b'\n');
        }
        Some(res)
    }

    /// The next byte, which stays to be read.
    pub fn peek(&mut self) -> Option<u8> {
        if self.refill() {
            let res = self.buf[self.at];
            Some(if res == b'\r' { b'\n' } else { res })
        } else {
            None
        }
    }

    pub fn skip_whitespace(&mut self) {
        while let Some(c) = self.peek() {
            if !c.is_ascii_whitespace() {
                break;
            }
            self.at += 1;
        }
    }

    /// The next run of bytes that are not whitespace, if the input has one.
    pub fn next_token(&mut self) -> Option<Vec<u8>> {
        self.skip_whitespace();
        let mut res = Vec::new();
        while let Some(c) = self.get() {
            if c.is_ascii_whitespace() {
                break;
            }
            res.push(c);
        }
        if res.is_empty() {
            None
        } else {
            Some(res)
        }
    }

    /// Whether the input has ended.
    pub fn is_exhausted(&mut self) -> bool {
        self.peek().is_none()
    }

    /// Whether only whitespace is left.
    pub fn is_empty(&mut self) -> bool {
        self.skip_whitespace();
        self.is_exhausted()
    }

    /// For the tester: whether a solution read all of its test. Always true for what is not a
    /// stored test, where asking would mean waiting for more input.
    pub fn check_empty(&mut self) -> bool {
        match self.source {
            None => self.is_empty(),
            Some(_) => true,
        }
    }

    pub fn read<T: Readable>(&mut self) -> T {
        T::read(self)
    }

    pub fn read_vec<T: Readable>(&mut self, size: usize) -> Vec<T> {
        (0..size).map(|_| self.read()).collect()
    }

    /// The next byte that is not whitespace.
    pub fn read_char(&mut self) -> u8 {
        self.skip_whitespace();
        self.get().expect("read past the end of input")
    }

    /// The next token as a string.
    pub fn read_string(&mut self) -> String {
        String::from_utf8(self.read_token()).expect("the input is not UTF-8")
    }

    /// The rest of the current line, without its end.
    pub fn read_line(&mut self) -> Vec<u8> {
        let mut res = Vec::new();
        while let Some(c) = self.get() {
            if c == b'\n' {
                break;
            }
            res.push(c);
        }
        res
    }

    pub fn read_int(&mut self) -> i32 {
        self.read()
    }

    pub fn read_long(&mut self) -> i64 {
        self.read()
    }

    pub fn read_size(&mut self) -> usize {
        self.read()
    }

    pub fn read_float(&mut self) -> f64 {
        self.read()
    }

    fn read_token(&mut self) -> Vec<u8> {
        self.next_token().expect("read past the end of input")
    }
}

impl Read for Input {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        for (i, c) in buf.iter_mut().enumerate() {
            match self.get() {
                Some(b) => *c = b,
                None => return Ok(i),
            }
        }
        Ok(buf.len())
    }
}

/// What [Input::read] can read. Implement it for types of your own.
pub trait Readable {
    fn read(input: &mut Input) -> Self;
}

/// A single character that is not whitespace.
impl Readable for u8 {
    fn read(input: &mut Input) -> Self {
        input.read_char()
    }
}

impl Readable for char {
    fn read(input: &mut Input) -> Self {
        input.read_char() as char
    }
}

/// A token as bytes: what a string of a task usually is.
impl Readable for Vec<u8> {
    fn read(input: &mut Input) -> Self {
        input.read_token()
    }
}

impl Readable for String {
    fn read(input: &mut Input) -> Self {
        input.read_string()
    }
}

macro_rules! read_integer {
    ($($t:ident)+) => {$(
        impl Readable for $t {
            fn read(input: &mut Input) -> Self {
                input.skip_whitespace();
                let mut c = input.get().expect("read past the end of input");
                let negative = c == b'-';
                if c == b'-' || c == b'+' {
                    c = input.get().expect("read past the end of input");
                }
                let mut res: $t = 0;
                loop {
                    assert!(c.is_ascii_digit(), "'{}' where a number is expected", c as char);
                    let digit = (c - b'0') as $t;
                    // subtracting for a negative number, so that the smallest one can be read
                    res = res.wrapping_mul(10);
                    res = if negative { res.wrapping_sub(digit) } else { res.wrapping_add(digit) };
                    match input.get() {
                        Some(next) if !next.is_ascii_whitespace() => c = next,
                        _ => break,
                    }
                }
                res
            }
        }
    )+};
}

read_integer!(i8 i16 i32 i64 i128 isize u16 u32 u64 u128 usize);

macro_rules! read_parsed {
    ($($t:ident)+) => {$(
        impl Readable for $t {
            fn read(input: &mut Input) -> Self {
                let token = input.read_string();
                token.parse().unwrap_or_else(|_| panic!("'{}' where a number is expected", token))
            }
        }
    )+};
}

read_parsed!(f32 f64);

macro_rules! read_tuple {
    ($($name:ident)+) => {
        impl<$($name: Readable),+> Readable for ($($name,)+) {
            fn read(input: &mut Input) -> Self {
                ($($name::read(input),)+)
            }
        }
    }
}

read_tuple! {T}
read_tuple! {T U}
read_tuple! {T U V}
read_tuple! {T U V X}
read_tuple! {T U V X Y}
read_tuple! {T U V X Y Z}
