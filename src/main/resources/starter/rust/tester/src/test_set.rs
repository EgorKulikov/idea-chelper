#[allow(dead_code)]
use algo_lib::io::input::Input;
use algo_lib::io::output::Output;
use std::fmt::Display;
#[cfg(not(feature = "test"))]
use std::fs::File;
#[cfg(not(feature = "test"))]
use std::io::Read;

pub(crate) trait TestSet {
    type TestId: Display + Clone;

    fn name(&self) -> &str;
    fn tests(&self) -> impl Iterator<Item = Self::TestId>;
    fn input(&self, test: &Self::TestId) -> Vec<u8>;
    fn output(&self, test: &Self::TestId, input: &[u8]) -> Option<Vec<u8>>;
    fn print_details(&self) -> bool;
    fn save_output(&self, _test: &Self::TestId, _output: &[u8]) {}
    fn output_diff(&self, _test: &Self::TestId) {}
    /// Tests kept in files can be run selectively and are linked to their files in the IDE.
    fn is_stored(&self) -> bool {
        false
    }
    /// What `save_output` kept for the test, if anything.
    fn saved_output(&self, _test: &Self::TestId) -> Option<Vec<u8>> {
        None
    }
}

pub(crate) struct SampleTests {
    pub(crate) task_folder: String,
}

#[cfg(feature = "test")]
impl SampleTests {
    fn test_path(&self) -> String {
        format!("tests/{}", self.task_folder)
    }
}

#[cfg(not(feature = "test"))]
impl SampleTests {
    fn test_path(&self) -> String {
        format!("{}/tests", crate::task_directory(&self.task_folder))
    }
}

impl TestSet for SampleTests {
    type TestId = String;

    fn name(&self) -> &str {
        "Sample tests"
    }

    fn tests(&self) -> impl Iterator<Item = Self::TestId> {
        let mut paths = std::fs::read_dir(self.test_path())
            .unwrap()
            .map(|res| res.unwrap())
            .collect::<Vec<_>>();
        paths.sort_by_key(|dir| dir.path());
        paths.into_iter().filter_map(|path| {
            if path.file_type().unwrap().is_file() {
                let path = path.path();
                match path.extension() {
                    None => None,
                    Some(extension) => {
                        if extension.to_str() == Some(crate::input_extension()) {
                            Some(path.file_stem().unwrap().to_str().unwrap().to_string())
                        } else {
                            None
                        }
                    }
                }
            } else {
                None
            }
        })
    }

    fn input(&self, test: &Self::TestId) -> Vec<u8> {
        let file = format!(
            "{}/{}.{}",
            self.test_path(),
            test,
            crate::input_extension()
        );
        std::fs::read(file).unwrap()
    }

    fn output(&self, test: &Self::TestId, _input: &[u8]) -> Option<Vec<u8>> {
        let file = format!(
            "{}/{}.{}",
            self.test_path(),
            test,
            crate::answer_extension()
        );
        std::fs::read(file).ok()
    }

    fn print_details(&self) -> bool {
        true
    }

    fn save_output(&self, test: &Self::TestId, output: &[u8]) {
        #[cfg(not(feature = "test"))]
        {
            let file = format!("{}/{}.out", self.test_path(), test);
            std::fs::write(file, output).unwrap();
        }
        #[cfg(feature = "test")]
        {
            let _ = (test, output);
        }
    }

    fn is_stored(&self) -> bool {
        true
    }

    fn saved_output(&self, test: &Self::TestId) -> Option<Vec<u8>> {
        std::fs::read(format!("{}/{}.out", self.test_path(), test)).ok()
    }

    fn output_diff(&self, test: &Self::TestId) {
        #[cfg(not(feature = "test"))]
        {
            let mut expected = String::new();
            let Ok(mut exp) = File::open(format!(
                "{}/{}.{}",
                self.test_path(),
                test,
                crate::answer_extension()
            )) else {
                return;
            };
            exp.read_to_string(&mut expected).unwrap();
            if expected.len() > 500 {
                return;
            }
            let mut actual = String::new();
            File::open(format!("{}/{}.out", self.test_path(), test))
                .unwrap()
            .read_to_string(&mut actual)
            .unwrap();
            println!(
                "{}",
                pretty_assertions::StrComparison::new(&expected, &actual)
            );
        }
        #[cfg(feature = "test")]
        {
            let _ = test;
        }
    }
}

pub trait GeneratedTestSet {
    type TestId: Display + Clone;

    // 1.75
    fn tests(&self) -> impl Iterator<Item = Self::TestId>;
    fn input(&self, test: &Self::TestId, input: &mut Output);
    fn output(&self, test: &Self::TestId, input: &mut Input, output: &mut Output) -> bool;
}

#[allow(dead_code)]
pub(crate) struct GeneratedTests<TestSet: GeneratedTestSet> {
    pub(crate) name: String,
    pub(crate) print_details: bool,
    pub(crate) set: TestSet,
}

impl<Set: GeneratedTestSet> TestSet for GeneratedTests<Set>
where
    Set::TestId: 'static,
{
    type TestId = Set::TestId;

    fn name(&self) -> &str {
        &self.name
    }

    fn tests(&self) -> impl Iterator<Item = Self::TestId> {
        #[cfg(feature = "test")]
        return self.set.tests().take(100);
        #[cfg(not(feature = "test"))]
        self.set.tests()
    }

    fn input(&self, test: &Self::TestId) -> Vec<u8> {
        let mut input_container = Vec::new();
        let mut input = Output::buf(&mut input_container);
        self.set.input(test, &mut input);
        input.flush();
        drop(input);
        input_container
    }

    fn output(&self, test: &Self::TestId, input: &[u8]) -> Option<Vec<u8>> {
        let mut output_container = Vec::new();
        let mut input = Input::slice(input);
        let mut output = Output::buf(&mut output_container);
        if self.set.output(test, &mut input, &mut output) {
            output.flush();
            drop(output);
            Some(output_container)
        } else {
            None
        }
    }

    fn print_details(&self) -> bool {
        self.print_details
    }
}
