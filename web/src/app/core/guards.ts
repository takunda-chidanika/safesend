import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { Role, Session } from './session';

const START_SCREEN: Record<Role, string> = { customer: '/payments', analyst: '/cases' };

/** Keeps people away from pages that cannot work for them. It protects nothing: the services do. */
export function only(role: Role): CanActivateFn {
  return () => {
    const session = inject(Session);
    if (!session.loggedIn()) {
      void session.login();
      return false;
    }
    return session.role() === role || inject(Router).parseUrl('/');
  };
}

/** Leads a logged-in person from `/` straight to their start screen. */
export const toStartScreen: CanActivateFn = () => {
  const role = inject(Session).role();
  return role ? inject(Router).parseUrl(START_SCREEN[role]) : true;
};
