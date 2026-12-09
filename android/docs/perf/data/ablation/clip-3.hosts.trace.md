trace window: 5370 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81     101.3     1.25     2.59
AndroidOwner:measureAndLayout                           164      56.6     0.35     1.75
animation                                                73      46.9     0.64     1.93
compose:lazy:prefetch:compose                            44      36.4     0.83     1.18
traversal                                                81      30.8     0.38     0.99
draw-VRI[MainActivity]                                   81      30.2     0.37     0.98
Compose:recompose                                        45      27.4     0.61     0.92
Record View#draw()                                       81      25.8     0.32     0.91
AndroidOwner:onTouch                                     96      25.1     0.26     7.47
input                                                    81      23.1     0.29     0.55
VRI[MainActivity]                                        81      23.0     0.28     0.55
compose:lazy:prefetch:execute:urgent                     14      22.1     1.58     2.07
AndroidOwner:draw                                        81      18.7     0.23     0.76
compose:lazy:prefetch:measure                            44      17.7     0.40     0.59

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               80     465.5     5.82    11.41
Drawing  0.00  0.00 #.00 #.00                            80     458.8     5.74    11.33
eglSwapBuffersWithDamageKHR                              80     419.8     5.25     6.20
egl::Surface::swapWithDamage                             80     419.3     5.24     6.19
WindowSurfaceVk::swapImpl                                80     419.0     5.24     6.19
WindowSurfaceVk::present                                 80     418.8     5.24     6.19
QueuePresentKHR                                          80     413.8     5.17     6.13
flush commands                                           81      21.3     0.26     0.38
~GraphicBuffer                                           80      14.7     0.18     0.29
freeBuffer                                               80      14.6     0.18     0.29
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      11.9     0.07     0.15
queueBuffer                                             160       9.2     0.06     0.14
reportMetricsWithPresentTime                             80       6.3     0.08     5.61
ContextVk::flushAndSubmitCommands                       162       5.4     0.03     0.09
