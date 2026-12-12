#!/usr/bin/env python3
"""Compare two unpacked Parakeet INT8 models on the fixed, public PT-BR development sample."""
import argparse
import csv
import io
import math
import random
import re
import tarfile
import unicodedata
from collections import defaultdict
from pathlib import Path

import numpy as np
import pyarrow.parquet as pq
import sherpa_onnx
import soundfile as sf

RATE = 16000
FLEURS = {
    'test': ('11844780464821256539', '13009426109299278463', '13494865126589488335',
             '15303650918049395662', '15392310955214678347', '15540683980807855599'),
    'dev': ('1088555081702852536', '1331833229962432141', '136235502130033299'),
}
CONTROLS = {
    'faber-address': 'Fala Orion está por aí', 'faber-ariel-question': 'Fala Ariel está por aí',
    'faber-create': 'Crie um lembrete', 'faber-reminder': 'Lembrete',
    'faber-reminder-truncated': 'Lembrete', 'edresson-orion': 'Orion',
    'faber-trailing-address': 'Está por aí Orion', 'faber-trailing-bruno': 'Está por aí Bruno',
    'faber-embridge': 'Embridge', 'faber-enbridge': 'Enbridge', 'edresson-embridge': 'Embridge',
    'edresson-enbridge': 'Enbridge', 'english-hello-too': 'Hello too',
}


def pcm16(audio, *, viewer_pcm16):
    waveform, rate = sf.read(audio)
    if rate != RATE or waveform.ndim != 1:
        raise ValueError('Expected mono 16 kHz audio')
    if viewer_pcm16:
        # Match the PCM16 WAV distributed by the dataset viewer for its float WAV source.
        encoded = io.BytesIO()
        sf.write(encoded, waveform, RATE, format='WAV', subtype='PCM_16')
        encoded.seek(0)
        return sf.read(encoded, dtype='int16')[0]
    return (waveform * 32768).clip(-32768, 32767).astype('<i2')


def noisy(pcm, seed):
    rng = random.Random(seed)
    samples = pcm.tolist()
    mixed = [.13 * x + .04 * (samples[i - 800] if i >= 800 else 0)
             + rng.gauss(0, 42) + 70 * math.sin(i * 2 * math.pi * 90 / RATE)
             for i, x in enumerate(samples)]
    return np.clip(mixed, -32768, 32767).astype('<i2')


def fixtures(data):
    columns = ['file', 'label', 'audio']
    coraa = pq.ParquetFile(data / 'coraa.parquet')
    records = next(coraa.iter_batches(batch_size=48, columns=columns)).to_pylist()
    if len(records) != 48:
        raise ValueError('Expected 48 CORAA recordings')
    for i, row in enumerate(records):
        pcm = pcm16(io.BytesIO(row['audio']['bytes']), viewer_pcm16=True)
        yield 'CORAA-1' if i < 24 else 'CORAA-2', row['file'], row['label'], pcm

    sequence = 0
    for split, ids in FLEURS.items():
        with (data / f'{split}.tsv').open(encoding='utf-8') as tsv:
            references = {row[1]: row[3] for row in csv.reader(tsv, delimiter='\t')}
        recordings = {}
        with tarfile.open(data / f'{split}.tar.gz', 'r|gz') as archive:
            for member in archive:
                name = Path(member.name).name
                if member.isfile() and Path(name).stem in ids:
                    recordings[name] = pcm16(io.BytesIO(archive.extractfile(member).read()), viewer_pcm16=False)
                    if len(recordings) == len(ids):
                        break
        for file_id in ids:
            name = file_id + '.wav'
            clean = np.pad(recordings[name], (4800, 4000))
            yield 'FLEURS-clean', name, references[name], clean
            yield 'FLEURS-noisy', name, references[name], noisy(clean, 40 + sequence)
            sequence += 1

    assets = Path(__file__).resolve().parents[2] / 'voice/service/src/androidTest/assets/reported_words_pt'
    for key, reference in CONTROLS.items():
        yield 'Synthetic', key, reference, np.fromfile(assets / (key + '.pcm'), dtype='<i2')


def words(text):
    folded = ''.join(c for c in unicodedata.normalize('NFD', text.lower()) if not unicodedata.combining(c))
    return re.findall('[a-z0-9]+', folded)


def edits(ref, heard):
    row = list(range(len(heard) + 1))
    for i, a in enumerate(ref, 1):
        previous, row = row, [i]
        for j, b in enumerate(heard, 1):
            row.append(min(row[-1] + 1, previous[j] + 1, previous[j - 1] + int(a != b)))
    return row[-1]


def measure(model, samples, beam):
    engine = sherpa_onnx.OfflineRecognizer.from_transducer(
        encoder=str(model / 'encoder.int8.onnx'), decoder=str(model / 'decoder.int8.onnx'),
        joiner=str(model / 'joiner.int8.onnx'), tokens=str(model / 'tokens.txt'),
        model_type='nemo_transducer', num_threads=3, hotwords_score=5,
        decoding_method='greedy_search' if beam == 1 else 'modified_beam_search', max_active_paths=beam,
    )
    totals = defaultdict(lambda: [0, 0, 0, 0])
    for group, _, reference, pcm in samples:
        stream = engine.create_stream()
        stream.accept_waveform(RATE, pcm.astype(np.float32) / 32768)
        engine.decode_stream(stream)
        reference_words = words(reference)
        errors = edits(reference_words, words(stream.result.text))
        counts = totals[group]
        counts[0] += 1
        counts[1] += len(reference_words)
        counts[2] += errors
        counts[3] += int(errors == 0)
    return totals


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('data', 'baseline', 'candidate'):
        parser.add_argument('--' + arg, type=Path, required=True)
    args = parser.parse_args()
    corpus = list(fixtures(args.data))
    short = [s for s in corpus if s[0] == 'CORAA-1' and len(s[3]) <= RATE * 3][:8]
    print('model\tpaths\tgroup\tclips\twords\terrors\texact\tWER')
    for label, path in [('baseline', args.baseline), ('candidate', args.candidate)]:
        for paths, samples in [(1, corpus), (5, short)]:
            for group, (clips, count, errors, exact) in measure(path, samples, paths).items():
                print(f'{label}\t{paths}\t{group}\t{clips}\t{count}\t{errors}\t{exact}\t{errors / count:.2%}', flush=True)


if __name__ == '__main__':
    main()
