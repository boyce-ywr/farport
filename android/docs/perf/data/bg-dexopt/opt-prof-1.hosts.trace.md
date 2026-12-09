trace window: 5382 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      45.3     0.56     1.15
AndroidOwner:measureAndLayout                           126      23.5     0.19     0.38
animation                                                74      17.6     0.24     0.42
traversal                                                81      15.4     0.19     0.67
draw-VRI[MainActivity]                                   81      14.7     0.18     0.65
input                                                    81      11.8     0.15     0.26
VRI[MainActivity]                                        81      11.6     0.14     0.25
compose:lazy:prefetch:compose                            46      11.6     0.25     0.43
compose:lazy:prefetch:measure                            46      11.0     0.24     0.39
Record View#draw()                                       81      10.5     0.13     0.59
compose:lazy:prefetch:execute:urgent                     16      10.0     0.62     0.86
TextStringSimpleNode::measure                           104       9.6     0.09     0.25
AndroidOwner:draw                                        80       9.3     0.12     0.58
Compose:recompose                                        46       9.0     0.19     0.34

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     478.1     5.90    10.59
Drawing  0.00  0.00 #.00 #.00                            81     470.9     5.81    10.49
eglSwapBuffersWithDamageKHR                              81     428.5     5.29     6.25
egl::Surface::swapWithDamage                             81     427.9     5.28     6.24
WindowSurfaceVk::swapImpl                                81     427.6     5.28     6.23
WindowSurfaceVk::present                                 81     427.4     5.28     6.23
QueuePresentKHR                                          81     421.8     5.21     6.15
flush commands                                           81      23.6     0.29     0.40
~GraphicBuffer                                           81      15.8     0.19     0.35
freeBuffer                                               81      15.7     0.19     0.35
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      13.1     0.08     0.16
queueBuffer                                             162       9.7     0.06     0.18
ContextVk::flushAndSubmitCommands                       162       6.0     0.04     0.10
reportMetricsWithPresentTime                             81       5.6     0.07     4.84
