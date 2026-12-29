import { Routes } from '@angular/router';
import { only, toStartScreen } from './core/guards';
import { askBeforeLeaving, CasePage } from './features/cases/case-page';
import { Cases } from './features/cases/cases';
import { Comparison } from './features/comparison/comparison';
import { LegalPage } from './features/legal/legal-page';
import { Payments } from './features/payments/payments';
import { Problems } from './features/problems/problems';
import { Start } from './features/start/start';

export const routes: Routes = [
  {
    path: '',
    pathMatch: 'full',
    component: Start,
    canActivate: [toStartScreen],
    title: 'SafeSend',
  },
  {
    path: 'payments',
    component: Payments,
    canActivate: [only('customer')],
    title: 'Payments - SafeSend',
  },
  { path: 'cases', component: Cases, canActivate: [only('analyst')], title: 'Cases - SafeSend' },
  {
    path: 'cases/:id',
    component: CasePage,
    canActivate: [only('analyst')],
    canDeactivate: [askBeforeLeaving],
    title: 'Case - SafeSend',
  },
  {
    path: 'comparison',
    component: Comparison,
    canActivate: [only('analyst')],
    title: 'Comparison - SafeSend',
  },
  {
    path: 'problems',
    component: Problems,
    canActivate: [only('analyst')],
    title: 'Problems - SafeSend',
  },
  {
    path: 'terms',
    component: LegalPage,
    title: 'Terms of use - SafeSend',
    data: { heading: 'Terms of use', file: 'terms' },
  },
  {
    path: 'privacy',
    component: LegalPage,
    title: 'Privacy notice - SafeSend',
    data: { heading: 'Privacy notice', file: 'privacy' },
  },
  { path: '**', redirectTo: '' },
];
