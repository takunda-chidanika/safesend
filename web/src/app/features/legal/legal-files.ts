import { HttpClient } from '@angular/common/http';
import { inject, Service } from '@angular/core';
import { map, Observable } from 'rxjs';
import { LegalBlock, parseLegalText } from './legal-text';

export type LegalFile = 'terms' | 'privacy';

/** Reads the legal texts. The build copies them from the `legal/` folder of the repository. */
@Service()
export class LegalFiles {
  private readonly http = inject(HttpClient);

  read(file: LegalFile): Observable<LegalBlock[]> {
    return this.http.get(`/legal/${file}.md`, { responseType: 'text' }).pipe(map(parseLegalText));
  }
}
