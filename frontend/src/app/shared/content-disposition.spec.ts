import { filenameFromDisposition } from './content-disposition';

describe('filenameFromDisposition (F-184 / SF-184-05)', () => {
  it('lit filename* plutôt que la forme RFC 2047 de Spring (le bug du 01/12)', () => {
    expect(filenameFromDisposition(
      `attachment; filename="=?UTF-8?Q?mon-rapport-v3.pdf?="; filename*=UTF-8''mon-rapport-v3.pdf`))
      .toBe('mon-rapport-v3.pdf');
  });

  it('décode les accents de filename*', () => {
    expect(filenameFromDisposition(`attachment; filename*=UTF-8''r%C3%A9sum%C3%A9%20final.pdf`))
      .toBe('résumé final.pdf');
  });

  it('décode une forme RFC 2047 seule (Q et B)', () => {
    expect(filenameFromDisposition('attachment; filename="=?UTF-8?Q?r=C3=A9sum=C3=A9_final.pdf?="'))
      .toBe('résumé final.pdf');
    expect(filenameFromDisposition('attachment; filename="=?UTF-8?B?csOpc3Vtw6kucGRm?="')).toBe('résumé.pdf');
  });

  it('garde un nom simple, avec ou sans guillemets', () => {
    expect(filenameFromDisposition('attachment; filename="conversation-c-1.md"')).toBe('conversation-c-1.md');
    expect(filenameFromDisposition('attachment; filename=radar.md')).toBe('radar.md');
  });

  it('rend null sans en-tête ni nom', () => {
    expect(filenameFromDisposition(null)).toBeNull();
    expect(filenameFromDisposition('attachment')).toBeNull();
  });
});
