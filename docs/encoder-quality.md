# Judging the encoder

No measure picks the photo a person would every time, so look at what the fit makes after changing
`Fitter.kt`, `Photo.kt`, `PhotoScore.kt` or the quick raster search.

`Im4QualitySheet` in `kim4/test@jvm` fits every image of a folder at 163 and 217 bytes. It writes a PNG of
each source, quick result and refined result, and `sheet.png` with all of them, to the folder that
`IM4_QUALITY_OUT` names. `FitTiming` beside it prints how long a fit takes and where the time goes. It
generates a photo, or takes one image to use instead.

```shell
./kotlin build -m kim4 -p jvm
version=$(sed -n '/^settings:/,/jvm:/s/^ *version: *//p' kim4/module.yaml)
stdlib=$(find ~/.cache/JetBrains/Kotlin ~/Library/Caches/JetBrains/Kotlin -name "kotlin-stdlib-$version.jar" \
    2>/dev/null | head -n 1)
out=build/artifacts/CompiledJvmArtifact
cp="$out/kim4jvm/kotlin-output:$out/kim4jvmTest/kotlin-output:$stdlib"
IM4_QUALITY_OUT=build/quality java -cp "$cp" org.meshtastic.kim4.Im4QualitySheet <image folder>
java -cp "$cp" org.meshtastic.kim4.FitTiming [image]
```

Compare a sheet with one from before the change, at the same images. Look for text that stops being legible
and for a photo that gets fewer cells for no gain in color.

## The longer tests

The JVM run holds the cases that the other targets are too slow for. `IM4_FUZZ_CASES` sets how many further
sketches it fits, and from 100 it also checks more photos with every candidate:

```shell
IM4_FUZZ_CASES=1000 ./kotlin test -m kim4 -p jvm
```
