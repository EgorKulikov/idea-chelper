use std::fs::File;
use std::io::Write;

/// How `true` and `false` are printed.
#[derive(Copy, Clone)]
pub enum BoolOutput {
    YesNo,
    YesNoCaps,
    PossibleImpossible,
    Custom(&'static str, &'static str),
}

impl BoolOutput {
    fn text(&self, value: bool) -> &'static str {
        match (self, value) {
            (BoolOutput::YesNo, true) => "Yes",
            (BoolOutput::YesNo, false) => "No",
            (BoolOutput::YesNoCaps, true) => "YES",
            (BoolOutput::YesNoCaps, false) => "NO",
            (BoolOutput::PossibleImpossible, true) => "Possible",
            (BoolOutput::PossibleImpossible, false) => "Impossible",
            (BoolOutput::Custom(yes, _), true) => yes,
            (BoolOutput::Custom(_, no), false) => no,
        }
    }
}

enum Destination<'s> {
    Buf(&'s mut Vec<u8>),
    Delegate(Box<dyn Write>),
}

/// Prints values: `out.print_line(answer);`, `out.print_line((a, b));` for values on one line,
/// `out.print_line(&vec);`, `out.print_per_line(&vec);`. What is printed is kept until `flush`,
/// which an interactive solution calls after every message.
pub struct Output<'s> {
    destination: Destination<'s>,
    buf: Vec<u8>,
    bool_output: BoolOutput,
    precision: Option<usize>,
    separator: u8,
}

impl<'s> Output<'s> {
    /// Prints to memory.
    pub fn buf(buf: &'s mut Vec<u8>) -> Self {
        Self::new(Destination::Buf(buf))
    }

    fn new(destination: Destination<'s>) -> Self {
        Self {
            destination,
            buf: Vec::with_capacity(Self::BUF_SIZE),
            bool_output: BoolOutput::YesNoCaps,
            precision: None,
            separator: b' ',
        }
    }
}

impl Output<'static> {
    pub fn stdout() -> Self {
        Self::delegate(std::io::stdout())
    }

    pub fn file(file: File) -> Self {
        Self::delegate(file)
    }

    pub fn delegate(delegate: impl Write + 'static) -> Self {
        Self::new(Destination::Delegate(Box::new(delegate)))
    }
}

impl Output<'_> {
    const BUF_SIZE: usize = 1 << 16;

    pub fn flush(&mut self) {
        if self.buf.is_empty() {
            return;
        }
        match &mut self.destination {
            Destination::Buf(buf) => buf.extend_from_slice(&self.buf),
            Destination::Delegate(delegate) => {
                delegate.write_all(&self.buf).unwrap();
                delegate.flush().unwrap();
            }
        }
        self.buf.clear();
    }

    pub fn print<T: Writable>(&mut self, value: T) {
        value.write(self);
    }

    pub fn print_line<T: Writable>(&mut self, value: T) {
        self.print(value);
        self.put(b'\n');
    }

    pub fn put(&mut self, byte: u8) {
        self.buf.push(byte);
        if self.buf.len() >= Self::BUF_SIZE {
            self.flush();
        }
    }

    /// Every value on a line of its own.
    pub fn print_per_line<T: Writable>(&mut self, values: &[T]) {
        for value in values {
            self.print_line(value);
        }
    }

    /// The values on one line, with the separator between them.
    pub fn print_iter<T: Writable, I: Iterator<Item = T>>(&mut self, iter: I) {
        let mut first = true;
        for value in iter {
            if first {
                first = false;
            } else {
                self.put(self.separator);
            }
            value.write(self);
        }
    }

    pub fn print_line_iter<T: Writable, I: Iterator<Item = T>>(&mut self, iter: I) {
        self.print_iter(iter);
        self.put(b'\n');
    }

    pub fn set_bool_output(&mut self, bool_output: BoolOutput) {
        self.bool_output = bool_output;
    }

    /// The number of digits after the point that floating point numbers are printed with.
    pub fn set_precision(&mut self, precision: usize) {
        self.precision = Some(precision);
    }

    pub fn reset_precision(&mut self) {
        self.precision = None;
    }

    /// What goes between the values of a tuple, a slice or an iterator; a space by default.
    pub fn set_separator(&mut self, separator: u8) {
        self.separator = separator;
    }
}

impl Write for Output<'_> {
    fn write(&mut self, buf: &[u8]) -> std::io::Result<usize> {
        self.buf.extend_from_slice(buf);
        if self.buf.len() >= Self::BUF_SIZE {
            self.flush();
        }
        Ok(buf.len())
    }

    fn flush(&mut self) -> std::io::Result<()> {
        self.flush();
        Ok(())
    }
}

/// What [Output::print] can print. Implement it for types of your own.
pub trait Writable {
    fn write(&self, output: &mut Output);

    /// How a slice of these is printed: with the separator between the values.
    fn write_slice(slice: &[Self], output: &mut Output)
    where
        Self: Sized,
    {
        output.print_iter(slice.iter());
    }
}

impl Writable for &str {
    fn write(&self, output: &mut Output) {
        output.write_all(self.as_bytes()).unwrap();
    }
}

impl Writable for String {
    fn write(&self, output: &mut Output) {
        output.write_all(self.as_bytes()).unwrap();
    }
}

impl Writable for char {
    fn write(&self, output: &mut Output) {
        let mut buf = [0; 4];
        output.write_all(self.encode_utf8(&mut buf).as_bytes()).unwrap();
    }
}

/// A byte is printed as the character it is, and bytes one after another: `Vec<u8>` is a string.
impl Writable for u8 {
    fn write(&self, output: &mut Output) {
        output.put(*self);
    }

    fn write_slice(slice: &[Self], output: &mut Output) {
        output.write_all(slice).unwrap();
    }
}

impl<T: Writable> Writable for [T] {
    fn write(&self, output: &mut Output) {
        T::write_slice(self, output);
    }
}

impl<T: Writable, const N: usize> Writable for [T; N] {
    fn write(&self, output: &mut Output) {
        self.as_slice().write(output);
    }
}

impl<T: Writable + ?Sized> Writable for &T {
    fn write(&self, output: &mut Output) {
        T::write(self, output);
    }
}

impl<T: Writable> Writable for Vec<T> {
    fn write(&self, output: &mut Output) {
        self.as_slice().write(output);
    }
}

impl Writable for () {
    fn write(&self, _output: &mut Output) {}
}

macro_rules! write_integer {
    ($($t:ident)+) => {$(
        impl Writable for $t {
            fn write(&self, output: &mut Output) {
                write!(output, "{}", self).unwrap();
            }
        }
    )+};
}

write_integer!(i8 i16 i32 i64 i128 isize u16 u32 u64 u128 usize);

macro_rules! write_float {
    ($($t:ident)+) => {$(
        impl Writable for $t {
            fn write(&self, output: &mut Output) {
                match output.precision {
                    Some(precision) => write!(output, "{:.*}", precision, self).unwrap(),
                    None => write!(output, "{}", self).unwrap(),
                }
            }
        }
    )+};
}

write_float!(f32 f64);

impl Writable for bool {
    fn write(&self, output: &mut Output) {
        output.bool_output.text(*self).write(output);
    }
}

/// `None` is printed as -1, the usual way to say that there is no answer.
impl<T: Writable> Writable for Option<T> {
    fn write(&self, output: &mut Output) {
        match self {
            None => (-1).write(output),
            Some(value) => value.write(output),
        }
    }
}

macro_rules! write_tuple {
    ($name0:ident $($name:ident: $id:tt)*) => {
        impl<$name0: Writable, $($name: Writable,)*> Writable for ($name0, $($name,)*) {
            fn write(&self, output: &mut Output) {
                self.0.write(output);
                $(
                output.put(output.separator);
                self.$id.write(output);
                )*
            }
        }
    }
}

write_tuple! {T}
write_tuple! {T U:1}
write_tuple! {T U:1 V:2}
write_tuple! {T U:1 V:2 X:3}
write_tuple! {T U:1 V:2 X:3 Y:4}
write_tuple! {T U:1 V:2 X:3 Y:4 Z:5}
