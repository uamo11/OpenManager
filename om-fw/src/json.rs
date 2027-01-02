//! Just enough JSON: the policy comes in, one object goes out.
//!
//! The reader is strict, because what it reads ends up as firewall rules run by root: anything odd
//! (a repeated key, text after the end, a number that is not one) is an error, never a guess.

use alloc::format;
use alloc::string::{String, ToString};
use alloc::vec::Vec;
use core::fmt::Write;

const MAX_DEPTH: usize = 32;

#[derive(Clone, Debug, PartialEq)]
pub enum Value {
    Null,
    Bool(bool),
    Int(i64),
    /// A number that is not a whole one of 64 bits, as it was written. Nothing here takes them.
    Decimal(String),
    Text(String),
    List(Vec<Value>),
    Map(Vec<(String, Value)>),
}

impl Value {
    pub fn text(t: &str) -> Value {
        Value::Text(t.to_string())
    }

    pub fn count(n: usize) -> Value {
        Value::Int(n as i64)
    }

    pub fn map(fields: Vec<(&str, Value)>) -> Value {
        Value::Map(fields.into_iter().map(|(k, v)| (k.to_string(), v)).collect())
    }

    pub fn texts(list: &[String]) -> Value {
        Value::List(list.iter().map(|t| Value::text(t)).collect())
    }

    pub fn get(&self, key: &str) -> Option<&Value> {
        match self {
            Value::Map(fields) => fields.iter().find(|(k, _)| k == key).map(|(_, v)| v),
            _ => None,
        }
    }

    pub fn to_json(&self) -> String {
        let mut out = String::new();
        self.write(&mut out);
        out
    }

    fn write(&self, out: &mut String) {
        match self {
            Value::Null => out.push_str("null"),
            Value::Bool(true) => out.push_str("true"),
            Value::Bool(false) => out.push_str("false"),
            Value::Int(n) => {
                let _ = write!(out, "{n}");
            }
            Value::Decimal(n) => out.push_str(n),
            Value::Text(t) => quote(t, out),
            Value::List(items) => {
                out.push('[');
                for (i, item) in items.iter().enumerate() {
                    if i > 0 {
                        out.push(',');
                    }
                    item.write(out);
                }
                out.push(']');
            }
            Value::Map(fields) => {
                out.push('{');
                for (i, (key, value)) in fields.iter().enumerate() {
                    if i > 0 {
                        out.push(',');
                    }
                    quote(key, out);
                    out.push(':');
                    value.write(out);
                }
                out.push('}');
            }
        }
    }
}

fn quote(t: &str, out: &mut String) {
    out.push('"');
    for c in t.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            c if (c as u32) < 0x20 || c == '\u{7f}' || c == '\u{2028}' || c == '\u{2029}' => {
                let _ = write!(out, "\\u{:04x}", c as u32);
            }
            c => out.push(c),
        }
    }
    out.push('"');
}

pub fn parse(text: &str) -> Result<Value, String> {
    let mut p = Parser { text, at: 0 };
    p.spaces();
    let value = p.value(0)?;
    p.spaces();
    if p.at != text.len() {
        return p.wrong("text after the end");
    }
    Ok(value)
}

struct Parser<'a> {
    text: &'a str,
    at: usize,
}

impl Parser<'_> {
    fn wrong<T>(&self, what: &str) -> Result<T, String> {
        Err(format!("bad JSON at byte {}: {what}", self.at))
    }

    fn peek(&self) -> Option<u8> {
        self.text.as_bytes().get(self.at).copied()
    }

    fn eat(&mut self, byte: u8) -> bool {
        let found = self.peek() == Some(byte);
        if found {
            self.at += 1;
        }
        found
    }

    fn spaces(&mut self) {
        while matches!(self.peek(), Some(b' ' | b'\t' | b'\n' | b'\r')) {
            self.at += 1;
        }
    }

    fn value(&mut self, depth: usize) -> Result<Value, String> {
        if depth > MAX_DEPTH {
            return self.wrong("too deep");
        }
        match self.peek() {
            Some(b'{') => self.object(depth),
            Some(b'[') => self.list(depth),
            Some(b'"') => Ok(Value::Text(self.string()?)),
            Some(b't') => self.word("true", Value::Bool(true)),
            Some(b'f') => self.word("false", Value::Bool(false)),
            Some(b'n') => self.word("null", Value::Null),
            Some(b'-' | b'0'..=b'9') => self.number(),
            Some(_) => self.wrong("not a value"),
            None => self.wrong("it ends too early"),
        }
    }

    fn word(&mut self, word: &str, value: Value) -> Result<Value, String> {
        if !self.text.as_bytes()[self.at..].starts_with(word.as_bytes()) {
            return self.wrong("not a value");
        }
        self.at += word.len();
        Ok(value)
    }

    fn object(&mut self, depth: usize) -> Result<Value, String> {
        self.at += 1;
        let mut fields: Vec<(String, Value)> = Vec::new();
        self.spaces();
        if self.eat(b'}') {
            return Ok(Value::Map(fields));
        }
        loop {
            self.spaces();
            if self.peek() != Some(b'"') {
                return self.wrong("a key was expected");
            }
            let key = self.string()?;
            if fields.iter().any(|(k, _)| *k == key) {
                return self.wrong("a repeated key");
            }
            self.spaces();
            if !self.eat(b':') {
                return self.wrong("':' was expected");
            }
            self.spaces();
            let value = self.value(depth + 1)?;
            fields.push((key, value));
            self.spaces();
            if self.eat(b'}') {
                return Ok(Value::Map(fields));
            }
            if !self.eat(b',') {
                return self.wrong("',' or '}' was expected");
            }
        }
    }

    fn list(&mut self, depth: usize) -> Result<Value, String> {
        self.at += 1;
        let mut items = Vec::new();
        self.spaces();
        if self.eat(b']') {
            return Ok(Value::List(items));
        }
        loop {
            self.spaces();
            items.push(self.value(depth + 1)?);
            self.spaces();
            if self.eat(b']') {
                return Ok(Value::List(items));
            }
            if !self.eat(b',') {
                return self.wrong("',' or ']' was expected");
            }
        }
    }

    fn digits(&mut self) -> usize {
        let start = self.at;
        while matches!(self.peek(), Some(b'0'..=b'9')) {
            self.at += 1;
        }
        self.at - start
    }

    fn number(&mut self) -> Result<Value, String> {
        let start = self.at;
        self.eat(b'-');
        let leading_zero = self.peek() == Some(b'0');
        let digits = self.digits();
        if digits == 0 || (leading_zero && digits > 1) {
            return self.wrong("not a number");
        }
        let mut whole = true;
        if self.eat(b'.') {
            whole = false;
            if self.digits() == 0 {
                return self.wrong("not a number");
            }
        }
        if matches!(self.peek(), Some(b'e' | b'E')) {
            whole = false;
            self.at += 1;
            if !self.eat(b'+') {
                self.eat(b'-');
            }
            if self.digits() == 0 {
                return self.wrong("not a number");
            }
        }
        let raw = &self.text[start..self.at];
        Ok(match raw.parse() {
            Ok(n) if whole => Value::Int(n),
            _ => Value::Decimal(raw.to_string()),
        })
    }

    fn string(&mut self) -> Result<String, String> {
        self.at += 1;
        let mut out = String::new();
        loop {
            // What needs no change goes in one piece. It ends at an ASCII byte, so never inside a
            // character of several bytes.
            let start = self.at;
            while matches!(self.peek(), Some(b) if b != b'"' && b != b'\\' && b >= 0x20) {
                self.at += 1;
            }
            out.push_str(&self.text[start..self.at]);
            match self.peek() {
                Some(b'"') => {
                    self.at += 1;
                    return Ok(out);
                }
                Some(b'\\') => {
                    self.at += 1;
                    out.push(self.escape()?);
                }
                Some(_) => return self.wrong("a control character inside a text"),
                None => return self.wrong("a text without its end"),
            }
        }
    }

    fn escape(&mut self) -> Result<char, String> {
        let Some(byte) = self.peek() else {
            return self.wrong("a text without its end");
        };
        let c = match byte {
            b'"' | b'\\' | b'/' => byte as char,
            b'b' => '\u{8}',
            b'f' => '\u{c}',
            b'n' => '\n',
            b'r' => '\r',
            b't' => '\t',
            b'u' => {
                self.at += 1;
                return self.unicode();
            }
            _ => return self.wrong("an unknown escape"),
        };
        self.at += 1;
        Ok(c)
    }

    fn unicode(&mut self) -> Result<char, String> {
        let first = self.four_hex()?;
        let code = if (0xd800..0xdc00).contains(&first) {
            if !(self.eat(b'\\') && self.eat(b'u')) {
                return self.wrong("half a character");
            }
            let second = self.four_hex()?;
            if !(0xdc00..0xe000).contains(&second) {
                return self.wrong("half a character");
            }
            0x10000 + ((first - 0xd800) << 10) + (second - 0xdc00)
        } else {
            first
        };
        match char::from_u32(code) {
            Some(c) => Ok(c),
            None => self.wrong("half a character"),
        }
    }

    fn four_hex(&mut self) -> Result<u32, String> {
        let mut code = 0;
        for _ in 0..4 {
            let Some(digit) = self.peek().and_then(|b| (b as char).to_digit(16)) else {
                return self.wrong("\\u needs four hex digits");
            };
            code = code * 16 + digit;
            self.at += 1;
        }
        Ok(code)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_nested_values() {
        let v = parse(" {\"a\" : [1, -2, [ ], [[3]], {}], \"b\":{\"c\":null,\"d\":true}, \"e\":\"x\"}\n").unwrap();
        assert_eq!(
            v.get("a"),
            Some(&Value::List(vec![
                Value::Int(1),
                Value::Int(-2),
                Value::List(vec![]),
                Value::List(vec![Value::List(vec![Value::Int(3)])]),
                Value::Map(vec![]),
            ]))
        );
        assert_eq!(v.get("b").and_then(|b| b.get("d")), Some(&Value::Bool(true)));
        assert_eq!(v.get("b").and_then(|b| b.get("c")), Some(&Value::Null));
        assert_eq!(v.get("nothing"), None);
        assert_eq!(Value::Null.get("a"), None);
    }

    #[test]
    fn what_it_writes_it_reads_back() {
        let v = Value::map(vec![
            ("text", Value::text("a\"b\\c\nd\u{1}\u{2028}ñ😀")),
            ("list", Value::List(vec![Value::Int(i64::MIN), Value::Bool(false), Value::Null])),
            ("odd \"key\"", Value::Decimal("1.5e-3".to_string())),
            ("none", Value::texts(&[])),
        ]);
        assert_eq!(parse(&v.to_json()).unwrap(), v);
    }

    #[test]
    fn hostile_text_stays_one_text() {
        assert_eq!(Value::text("\"}\n\u{0}").to_json(), "\"\\\"}\\n\\u0000\"");
    }

    #[test]
    fn escapes() {
        assert_eq!(parse(r#""\u0041\n\t\/\\\"\u00f1\ud83d\ude00""#).unwrap(), Value::text("A\n\t/\\\"ñ😀"));
    }

    #[test]
    fn numbers_that_are_not_whole_stay_as_written() {
        assert_eq!(parse("10.5").unwrap(), Value::Decimal("10.5".to_string()));
        assert_eq!(parse("1e4").unwrap(), Value::Decimal("1e4".to_string()));
        assert_eq!(parse("99999999999999999999").unwrap(), Value::Decimal("99999999999999999999".to_string()));
    }

    #[test]
    fn malformed_input_is_an_error() {
        for bad in [
            "", " ", "{", "}", "[", "[1", "[1,", "[1,]", "[,1]", "[1 2]", "{\"a\"}", "{\"a\":}", "{\"a\":1,}",
            "{a:1}", "{1:1}", "{\"a\":1 \"b\":2}", "tru", "nul", "True", "01", "-", "1.", ".5", "1e", "+1", "0x10",
            "\"", "\"a", "\"\\", "\"\\x\"", "\"\\u12\"", "\"\\u12g4\"", "\"\\ud800\"", "\"\\ud800\\u0041\"",
            "\"\\udc00\"", "\"\n\"", "1 1", "{} {}", "{\"a\":1,\"a\":2}", "nan", "'a'", "ñ", "\"ñ",
        ] {
            assert!(parse(bad).is_err(), "{bad:?} was taken");
        }
    }

    #[test]
    fn too_deep_is_an_error_and_not_a_crash() {
        assert!(parse(&"[".repeat(100_000)).is_err());
        let deep = |n: usize| format!("{}{}", "[".repeat(n), "]".repeat(n));
        assert!(parse(&deep(MAX_DEPTH)).is_ok());
        assert!(parse(&deep(MAX_DEPTH + 2)).is_err());
    }
}
