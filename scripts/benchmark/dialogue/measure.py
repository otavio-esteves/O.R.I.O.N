"""Replay synthetic prompts against an isolated local Ollama CPU model, never Android data.

The reference pattern is a review aid only. Inspect the full response for contradictions,
unsupported claims and echoing the question before assigning semantic correctness.
"""
import argparse
import base64
import json
from pathlib import Path
import re
import unicodedata
import urllib.request


def generate(args, prompt):
    if args.no_thinking:
        prompt += '<think>\n\n</think>\n\n'
    payload = dict(model=args.model, raw=True, stream=False, prompt=prompt, keep_alive='10m',
                   options=dict(num_ctx=1024, num_predict=96, num_thread=2, temperature=0, repeat_penalty=1.0))
    request = urllib.request.Request(f'http://127.0.0.1:{args.port}/api/generate', json.dumps(payload).encode(),
                                     {'Content-Type': 'application/json'})
    with urllib.request.urlopen(request, timeout=180) as response:
        return json.load(response)['response'].strip()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('corpus', choices=('development', 'validation', 'transfer', 'roles'))
    parser.add_argument('--model', required=True)
    parser.add_argument('--port', type=int, required=True)
    parser.add_argument('--no-thinking', action='store_true', help='Append the empty thinking block for Qwen3/3.5')
    parser.add_argument('--prompts', type=Path)
    args = parser.parse_args()
    corpus = Path(__file__).with_name(args.corpus + '.tsv').read_text(encoding='utf8').splitlines()
    prompts = args.prompts or Path('build/dialogue', args.corpus + '.prompts')
    inputs = prompts.read_text(encoding='utf8').splitlines()
    if not corpus or len(corpus) != len(inputs):
        raise ValueError('Regenerate prompt fixtures before measuring')
    for index, (case, entry) in enumerate(zip(corpus, inputs)):
        group, _, _, reference = case.split('\t')
        route, encoded = entry.split('\t')
        text = base64.b64decode(encoded, validate=True).decode()
        if route not in ('model', 'local'):
            raise ValueError('Unknown route')
        answer = text if route == 'local' else generate(args, text)
        folded = ''.join(c for c in unicodedata.normalize('NFD', answer.lower()) if not unicodedata.combining(c))
        print(json.dumps(dict(index=index, group=group, route=route, answer=answer,
                              contains_reference=bool(re.search(reference, folded))), ensure_ascii=False), flush=True)


if __name__ == '__main__':
    main()
