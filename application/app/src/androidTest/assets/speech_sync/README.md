# Speech sync media

The videos and subtitles for `AudioFromMediaTest`. It plays them as a stream and as a local file.

| File | Content |
|---|---|
| `speech.mkv` | 40 s, VP8 video and Vorbis audio. Silence, with a voice starting at 20.9 s and at 30.9 s |
| `silence.mkv` | 60 s, VP8 video and Vorbis audio. No voice at all |
| `late_2s.srt` | One line for each voice, 2 s late: at 22.9 s and at 32.9 s. The right subtitle delay is -2 s |
| `early_2s.srt` | One line for each voice, 2 s early: at 18.9 s and at 28.9 s. The right subtitle delay is +2 s |

The voices are `speech_a.wav` and `speech_b.wav` from `application/vlc-android/test/resources/audio/`. Both sources are in the public domain:

- `speech_a.wav`: LibriVox, Short Poetry Collection 175, "The Amaranth", <https://archive.org/details/spc175_1801_librivox>
- `speech_b.wav`: LibriVox, Short Poetry Collection 181, "The Bride of Corinth", <https://archive.org/details/spc181_1807_librivox>

`speech.mkv` was made by placing the clips at 20 s and 30 s in 40 s of silence (`speech.wav`, 16 kHz mono 16-bit), then encoding with GStreamer:

```
gst-launch-1.0 matroskamux name=m ! filesink location=speech.mkv \
  videotestsrc pattern=ball num-buffers=400 ! video/x-raw,width=160,height=90,framerate=10/1 ! vp8enc deadline=1 keyframe-max-dist=10 target-bitrate=30000 ! queue ! m. \
  filesrc location=speech.wav ! wavparse ! audioconvert ! audioresample ! audio/x-raw,rate=48000 ! vorbisenc quality=0.4 ! queue ! m.
```

`silence.mkv` was made with GStreamer:

```
gst-launch-1.0 matroskamux name=m ! filesink location=silence.mkv \
  videotestsrc pattern=ball num-buffers=600 ! video/x-raw,width=160,height=90,framerate=10/1 ! vp8enc deadline=1 keyframe-max-dist=10 target-bitrate=30000 ! queue ! m. \
  audiotestsrc wave=silence num-buffers=2813 samplesperbuffer=1024 ! audio/x-raw,rate=48000,channels=1 ! vorbisenc quality=0.4 ! queue ! m.
```
