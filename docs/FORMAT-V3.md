# ColorCode format 3 / appearance 2 (seven-color Square)

**Experimental.** Format 3 uses all seven palette colors, including black and white, as data. The app creates it only when seven colors are selected; new codes default to [format 1](FORMAT.md). Release v0.1.0 and earlier cannot read format 3.

Everything in [format 1](FORMAT.md) applies except the changes below: grids, finders, timing, quiet zone, the 16-byte frame, CRC, Reed–Solomon parameters and interleaving are the same. The header's format byte (offset 4) is `03` and its appearance byte (offset 5) is `02`. No other pair is valid for this layout.

> Unreleased development builds from October 2026 wrote this encoding as format 2 / appearance 2. Released format 2 is the unrelated [five-color encoding](FORMAT-V2.md), so that number was withdrawn. Images made by those builds are not readable and must be created again.

## Optional lossless compression

Header byte 7 is `00` for raw bytes or `01` for a single zlib-wrapped DEFLATE stream (RFC 1950, no preset dictionary). Reject every other value. Formats 1 and 2 still require zero. Existing raw seven-color frames remain valid. Readers predating this extension reject compressed frames.

Accept at most 65,536 original bytes. Use compression only when the complete stream is strictly shorter than the input. The selected grid must fit the **stored** bytes. Header bytes 8–11 give their count, and the CRC-32 covers header bytes 0–11 and exactly that many stored bytes. Padding and error correction are unchanged.

After correcting errors and validating the header, length, CRC and zero padding, inflate only when flagged. Reject malformed or truncated streams, dictionary requests, trailing bytes (including another stream), output no longer than the stored data, and expansion beyond 65,536 bytes. Return the exact original bytes. Different zlib encoders may produce different valid streams, so retain the stored representation to reproduce a preview.

## Palette and reservations

IDs 0–5 have the format 1 colors. ID 6 is magenta `#ff00ff`, which differs from format 2's `#cc33cc`. All seven IDs carry data.

Seven 4×4 calibration patches cover `x=9+4c..12+4c`, `y=n-4..n-1` for `c=0..6`.

A version marker covers `x=9..40`, `y=1..3`: three identical rows holding the 32-bit word `0x43430302`, most significant bit first, black for 1 and white for 0. The bytes are `43 43`, format `03`, appearance `02`. Marker cells are structural and have no error correction, so a damaged marker prevents reading.

## Data tiles

Structural, marker and calibration modules are solid. Every other module is filled with neutral gray `#b8b8b8`, with its data color in an inner square inset by `ceil(s/5)` pixels on each side at `s` pixels per module. The gray border keeps black and white data from forming finder-like runs. Scales 5–16 are allowed. At the default scale of 8 the colored part is 4×4 pixels.

## Packing and capacity

Read the interleaved protected stream most significant bit first in groups of 14 bits, zero-padding the last group on the right. Write each group as exactly five base-7 digits, most significant first. Of the 16,807 five-digit words, 423 are unused.

Enumerate data positions row-major. At `(x,y)`, store `(digit + m) mod 7` with `m = (x + 2y + ((xy) mod 3)) mod 7`. Positions left over after the last digit hold digit zero, masked the same way.

| Grid | Data modules | Frame bytes | Protected stream | Filler modules | Stored payload bytes |
|---:|---:|---:|---:|---:|---:|
| 57 | 2,703 | 817 | 945 | 3 | 801 |
| 89 | 7,311 | 2,230 | 2,550 | 21 | 2,214 |
| 129 | 15,951 | 4,878 | 5,582 | 1 | 4,862 |

The stream budget is `floor(floor(data modules / 5) * 14 / 8)` bytes. Use the largest frame whose length plus `32 * ceil(length / 223)` fits; the payload is 16 bytes less.

When decoding, replace an unused word with zero bits in place, without shifting later groups, and let Reed–Solomon repair the two or three affected bytes. Reject nonzero tail padding and nonzero filler. One wrong module can damage up to three stream bytes, compared with one in format 1, against the same limit of 16 per block.

## Reading

For each candidate geometry the reader tries format 1, then 2, then 3. Formats 1 and 2 are sampled exactly as before, so nothing resembling a version marker can make a released code unreadable. A result is returned only if the corrected header names the format being tried and the CRC and padding are valid, so one format cannot be returned as another.

For format 3 the reader also requires:

- Every marker module to match. Black needs luminance ≤100 and white ≥155, and each must be within a squared chroma distance of 2500 from this symbol's own black finder center or white finder ring. Chroma distance subtracts the mean channel difference first, which tolerates color casts and uneven brightness.
- The five chromatic calibration patches to have a channel spread of at least 35, and all seven to pass the pairwise and palette distance checks.

Data tiles are sampled at the center and ±0.10 module, inside the gray border. Colors are first matched to the nearest calibration patch. If that fails the frame checks, one more attempt matches by chroma, allowing for the lower brightness and saturation of small tiles in photographs:

```
t = clamp((mean(p) - mean(black)) / (mean(white) - mean(black)), 0, 1)
u = p - (black + t * (white - black))
C(p) = u - mean(u)
```

Start with the nearer of black and white, scored `|C(p)|²`. For each chromatic ID in order, with `v = C(calibration)`, fit `gain = clamp(C(p)·v / |v|², 0.35, 1.5)` and score `|C(p) - gain*v|²`. The lowest score wins. The same frame checks apply.

## Status

Tests cover PNG round trips at full capacity on every grid, damage and correction limits, invalid headers, color casts, synthetic perspective, blur, JPEG and monitor banding, and that no format is read as another. Synthetic tests do not establish camera or print reliability. See [the verification record](../evidence/seven-color-format-3/README.md) for measurements and remaining work.
