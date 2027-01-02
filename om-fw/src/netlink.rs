//! Talking to the kernel through netlink. What it answers is read with bounds checks, never by
//! casting a pointer.

use crate::sys::{self, Errno, Fd};
use alloc::vec;
use alloc::vec::Vec;

type Result<T> = core::result::Result<T, Errno>;

const HEADER: usize = 16;
const F_REQUEST: u16 = 0x1;
const F_ACK: u16 = 0x4;
const F_DUMP: u16 = 0x300;
const ERROR: u16 = 2;
const DONE: u16 = 3;
/// The kernel never sends more than 32 KB at once.
const BUFFER: usize = 64 * 1024;
const TIMEOUT_SECONDS: u8 = 3;
/// A message that is cut, or that does not fit.
const BAD: Errno = Errno(libc::EBADMSG);

pub fn u16_at(bytes: &[u8], at: usize) -> Option<u16> {
    Some(u16::from_ne_bytes(bytes.get(at..at.checked_add(2)?)?.try_into().ok()?))
}

pub fn u32_at(bytes: &[u8], at: usize) -> Option<u32> {
    Some(u32::from_ne_bytes(bytes.get(at..at.checked_add(4)?)?.try_into().ok()?))
}

fn aligned(len: usize) -> usize {
    (len + 3) & !3
}

#[derive(Debug, PartialEq)]
struct Message<'a> {
    kind: u16,
    seq: u32,
    body: &'a [u8],
}

/// Takes the next message off what was received.
fn next_message<'a>(rest: &mut &'a [u8]) -> Result<Option<Message<'a>>> {
    if rest.is_empty() {
        return Ok(None);
    }
    let len = u32_at(rest, 0).ok_or(BAD)? as usize;
    let kind = u16_at(rest, 4).ok_or(BAD)?;
    let seq = u32_at(rest, 8).ok_or(BAD)?;
    let body = rest.get(HEADER..len).ok_or(BAD)?;
    *rest = rest.get(aligned(len)..).unwrap_or(&[]);
    Ok(Some(Message { kind, seq, body }))
}

/// The attributes (type, data) after the fixed part of a message.
pub fn attributes(mut rest: &[u8]) -> Vec<(u16, &[u8])> {
    let mut list = Vec::new();
    while let (Some(len), Some(kind)) = (u16_at(rest, 0), u16_at(rest, 2)) {
        let Some(data) = rest.get(4..len as usize) else {
            break;
        };
        list.push((kind, data));
        rest = rest.get(aligned(len as usize)..).unwrap_or(&[]);
    }
    list
}

/// What an ERROR or DONE message says: 0 is that all went well.
fn outcome(body: &[u8]) -> Result<()> {
    match u32_at(body, 0).map_or(0, |code| code as i32) {
        0 => Ok(()),
        code => Err(Errno(code.wrapping_neg())),
    }
}

pub struct Netlink {
    socket: Fd,
    seq: u32,
    buffer: Vec<u8>,
}

impl Netlink {
    pub fn open(protocol: i32) -> Result<Netlink> {
        Ok(Netlink { socket: sys::netlink(protocol, TIMEOUT_SECONDS)?, seq: 0, buffer: vec![0; BUFFER] })
    }

    fn send(&mut self, kind: u16, flags: u16, body: &[u8]) -> Result<()> {
        self.seq = self.seq.wrapping_add(1);
        let mut message = Vec::with_capacity(HEADER + body.len());
        message.extend_from_slice(&((HEADER + body.len()) as u32).to_ne_bytes());
        message.extend_from_slice(&kind.to_ne_bytes());
        message.extend_from_slice(&flags.to_ne_bytes());
        message.extend_from_slice(&self.seq.to_ne_bytes());
        message.extend_from_slice(&0u32.to_ne_bytes());
        message.extend_from_slice(body);
        // Without an address it goes to the kernel.
        if self.socket.write(&message)? == message.len() {
            Ok(())
        } else {
            Err(BAD)
        }
    }

    /// Fills the buffer and returns how much of it is good.
    fn receive(&mut self) -> Result<usize> {
        loop {
            match sys::receive(&self.socket, &mut self.buffer)? {
                (_, false) => {}
                (n, true) if n > self.buffer.len() => return Err(BAD),
                (n, true) => return Ok(n),
            }
        }
    }

    /// Asks for a list; `each` gets the type and the body of every item.
    pub fn dump(&mut self, kind: u16, body: &[u8], each: &mut dyn FnMut(u16, &[u8])) -> Result<()> {
        self.send(kind, F_REQUEST | F_DUMP, body)?;
        loop {
            let got = self.receive()?;
            let mut rest = &self.buffer[..got];
            while let Some(message) = next_message(&mut rest)? {
                if message.seq != self.seq {
                    continue;
                }
                match message.kind {
                    DONE | ERROR => return outcome(message.body),
                    kind => each(kind, message.body),
                }
            }
        }
    }

    /// Asks for something to be done and waits for the answer.
    pub fn request(&mut self, kind: u16, body: &[u8]) -> Result<()> {
        self.send(kind, F_REQUEST | F_ACK, body)?;
        loop {
            let got = self.receive()?;
            let mut rest = &self.buffer[..got];
            while let Some(message) = next_message(&mut rest)? {
                if message.seq == self.seq && message.kind == ERROR {
                    return outcome(message.body);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn message(kind: u16, seq: u32, body: &[u8]) -> Vec<u8> {
        let mut m = ((HEADER + body.len()) as u32).to_ne_bytes().to_vec();
        m.extend_from_slice(&kind.to_ne_bytes());
        m.extend_from_slice(&[0, 0]);
        m.extend_from_slice(&seq.to_ne_bytes());
        m.extend_from_slice(&[0; 4]);
        m.extend_from_slice(body);
        m.resize(aligned(m.len()), 0);
        m
    }

    #[test]
    fn walks_messages_with_padding() {
        let mut all = message(20, 7, b"abcde");
        all.extend(message(DONE, 7, &[0; 4]));
        let mut rest = &all[..];
        assert_eq!(next_message(&mut rest).unwrap(), Some(Message { kind: 20, seq: 7, body: b"abcde" }));
        assert_eq!(next_message(&mut rest).unwrap(), Some(Message { kind: DONE, seq: 7, body: &[0; 4] }));
        assert_eq!(next_message(&mut rest).unwrap(), None);
    }

    #[test]
    fn a_wrong_length_is_an_error_and_ends() {
        let good = message(20, 1, &[1, 2, 3, 4]);
        for cut in 1..good.len() {
            assert!(next_message(&mut &good[..cut]).is_err(), "{cut}");
        }
        for len in [0u32, 1, 15, 21, u32::MAX] {
            let mut bad = good.clone();
            bad[..4].copy_from_slice(&len.to_ne_bytes());
            assert!(next_message(&mut &bad[..]).is_err(), "{len}");
        }
    }

    #[test]
    fn errors_have_their_number() {
        assert!(outcome(&0i32.to_ne_bytes()).is_ok());
        assert_eq!(outcome(&(-libc::ENOENT).to_ne_bytes()), Err(Errno(libc::ENOENT)));
        assert!(outcome(&i32::MIN.to_ne_bytes()).is_err());
        assert!(outcome(&[]).is_ok());
    }

    #[test]
    fn attributes_never_leave_the_message() {
        let mut bytes = Vec::new();
        for (kind, data) in [(1u16, &b"abc"[..]), (2, &b"wxyz"[..])] {
            bytes.extend_from_slice(&((4 + data.len()) as u16).to_ne_bytes());
            bytes.extend_from_slice(&kind.to_ne_bytes());
            bytes.extend_from_slice(data);
            bytes.resize(aligned(bytes.len()), 0);
        }
        assert_eq!(attributes(&bytes), [(1, &b"abc"[..]), (2, &b"wxyz"[..])]);
        assert_eq!(attributes(&bytes[..bytes.len() - 1]).len(), 1);
        assert!(attributes(&[0; 64]).is_empty());
        assert!(attributes(&[0xff; 64]).is_empty());
    }

    #[test]
    fn reads_nothing_out_of_bounds() {
        assert_eq!(u32_at(&[1, 0, 0], 0), None);
        assert_eq!(u32_at(&[0; 8], usize::MAX), None);
        assert_eq!(u16_at(&[0; 8], 7), None);
    }
}
