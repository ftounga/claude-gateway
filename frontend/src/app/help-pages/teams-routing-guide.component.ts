import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';
import { MatButtonModule } from '@angular/material/button';
import { MatCardModule } from '@angular/material/card';
import { MatIconModule } from '@angular/material/icon';

/**
 * **Ventiler Teams vers les sujets — comment ça marche** (F-300 / SF-300-06).
 *
 * <p>Page statique : le parcours (relever → ventiler → valider → déposer → traiter → rendre compte), ce qui reste
 * sous le contrôle de l'utilisateur, ce qui marque ses conversations lues, les limites et la correction d'une
 * mauvaise ventilation. Même texte, en substance, dans le chat d'aide (`help/10-ventiler-teams.md`).</p>
 */
@Component({
  selector: 'app-teams-routing-guide',
  imports: [RouterLink, MatCardModule, MatButtonModule, MatIconModule],
  templateUrl: './teams-routing-guide.component.html',
  styleUrl: './teams-routing-guide.component.scss',
})
export class TeamsRoutingGuideComponent {
  /** Les étapes du parcours, dans l'ordre. */
  readonly steps: readonly { title: string; text: string }[] = [
    {
      title: 'Relever',
      text: 'Dans le terminal du poste, menu ▾ du bouton 💬 : « Toutes mes conversations non lues ». '
        + 'Le poste ouvre chaque conversation non lue dans Teams et en relève les nouveaux messages.',
    },
    {
      title: 'Ventiler',
      text: '« Ventiler vers les sujets » propose un sujet par conversation : la mémoire (où vous l’avez rangée '
        + 'ou envoyée la dernière fois), les tickets cités qu’un seul sujet connaît, puis l’analyse de l’agent pour '
        + 'le reste.',
    },
    {
      title: 'Valider',
      text: 'Chaque ligne montre « conversation → sujet proposé », la source et l’indice. Changez le sujet si '
        + 'besoin, ou choisissez « À ranger », puis « Valider la ventilation ».',
    },
    {
      title: 'Déposer',
      text: 'Chaque conversation devient une carte Teams en attente dans son sujet, exactement comme si vous aviez '
        + 'cliqué 💬 dans ce sujet.',
    },
    {
      title: 'Traiter',
      text: 'Si vous le demandez, un agent par sujet traite ses cartes, plusieurs sujets en parallèle.',
    },
    {
      title: 'Rendre compte',
      text: 'Le terminal du poste résume, sujet par sujet : ce qui est arrivé, ce qui a été fait, ce qui vous attend.',
    },
  ];
}
