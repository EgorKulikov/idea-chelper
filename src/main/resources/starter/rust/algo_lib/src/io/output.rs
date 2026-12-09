use std::io::Write;

/// Prints values. What is printed is kept until `flush`, which an interactive solution calls
/// after every message.
pub struct Output<'a> {
    destination: Box<dyn Write + 'a>,
    buf: Vec<u8>,
}

impl<'a> Output<'a> {
    const BUF_SIZE: usize = 1 << 16;

    pub fn new(destination: Box<dyn Write + 'a>) -> Self {
        Self {
            destination,
            buf: Vec::with_capacity(Self::BUF_SIZE),
        }
    }

    pub fn print<T: ToString>(&mut self, value: T) {
        self.buf.extend_from_slice(value.to_string().as_bytes());
        if self.buf.len() >= Self::BUF_SIZE {
            self.flush();
        }
    }

    pub fn println<T: ToString>(&mut self, value: T) {
        self.print(value);
        self.print('\n');
    }

    pub fn flush(&mut self) {
        self.destination.write_all(&self.buf).unwrap();
        self.destination.flush().unwrap();
        self.buf.clear();
    }
}
