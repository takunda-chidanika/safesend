import { HttpClient, HttpContext } from '@angular/common/http';
import { inject, Service } from '@angular/core';
import { map, Observable } from 'rxjs';
import { BACKGROUND } from '../../core/token-interceptor';

/** An event that a service could not use. Never its content. */
export interface SetAsideEvent {
  readonly id: string;
  /** `WALLET`, `CASES` or `FRAUD`, and new ones must stay readable. */
  readonly service: string;
  /** Such as `transfer.scored/3/17`. */
  readonly position: string;
  /** A code. New ones can appear at any time. */
  readonly reason: string;
  /** UTC. */
  readonly setAsideAt: string;
  /** `OPEN`, `SENDING` or `SENT`. Only an open one can be sent. */
  readonly status: string;
}

export interface SetAsideEvents {
  /** The open ones first, then the newest. */
  readonly events: readonly SetAsideEvent[];
  readonly openCount: number;
  readonly hasMore: boolean;
}

const URL = '/api/set-aside-events';
const UUID = /^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;

/** The calls of the case service. An answer of another form is an error. */
@Service()
export class ProblemsApi {
  private readonly http = inject(HttpClient);

  /** With `background` it can never lead to the login page. */
  list(background = false): Observable<SetAsideEvents> {
    const context = new HttpContext().set(BACKGROUND, background);
    return this.http.get<unknown>(URL, { context }).pipe(map(toList));
  }

  /** A second call for the same event does nothing more. */
  replay(id: string): Observable<SetAsideEvent> {
    return this.http.post<unknown>(`${URL}/${encodeURIComponent(id)}/replay`, null).pipe(
      map((answer) => {
        const event = toEvent(answer);
        if (event.id !== id) throw new Error('The answer is about another event.');
        return event;
      }),
    );
  }
}

function toList(answer: unknown): SetAsideEvents {
  const { events, openCount, hasMore } = fields(answer);
  if (!Array.isArray(events) || typeof hasMore !== 'boolean') throw broken();
  if (typeof openCount !== 'number' || !Number.isInteger(openCount) || openCount < 0) {
    throw broken();
  }
  return { events: events.map(toEvent), openCount, hasMore };
}

function toEvent(answer: unknown): SetAsideEvent {
  const found = fields(answer);
  const text = (name: string): string => {
    const value = found[name];
    if (typeof value !== 'string' || !value) throw broken();
    return value;
  };
  const event = {
    id: text('id'),
    service: text('service'),
    position: text('position'),
    reason: text('reason'),
    setAsideAt: text('setAsideAt'),
    status: text('status'),
  };
  // The ID goes into an address, and the date pipe fails on a time that is none.
  if (!UUID.test(event.id) || Number.isNaN(Date.parse(event.setAsideAt))) throw broken();
  return event;
}

function fields(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null) throw broken();
  return value as Record<string, unknown>;
}

function broken(): Error {
  return new Error('The answer about the set-aside events has another form.');
}
